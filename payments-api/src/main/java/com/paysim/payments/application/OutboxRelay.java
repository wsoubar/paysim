package com.paysim.payments.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.paysim.payments.domain.OutboxEvent;
import com.paysim.payments.domain.OutboxEventRepository;
import com.paysim.payments.infrastructure.kafka.PaymentKafkaTopicsConfiguration;

import tools.jackson.databind.ObjectMapper;

/**
 * Relay do transactional outbox para o tópico {@code payments.events}.
 *
 * <p>Cada rodada reivindica um lote em transação curta (apenas a cabeça
 * não publicada de cada pagamento, com lease) e publica fora dela: a chave
 * Kafka é o {@code payment_id} e o valor é o envelope JSON gravado no
 * outbox. {@code published_at} só é gravado depois do ACK do broker dentro
 * do prazo configurado; erro ou timeout incrementa {@code attempts},
 * registra {@code last_error}, limpa o claim e mantém o evento elegível —
 * inclusive o evento seguinte do mesmo pagamento, que nunca é reivindicado
 * enquanto o anterior estiver pendente.</p>
 *
 * <p>Se o broker confirmar e a gravação de {@code published_at} falhar (ou
 * o processo cair nessa janela), o evento continua não publicado e será
 * republicado: a entrega é at-least-once e o consumidor deduplica por
 * {@code event_id}.</p>
 */
@Service
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private static final int MAX_ERROR_LENGTH = 512;

    private final OutboxEventRepository outboxRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final TransactionTemplate transactionTemplate;
    private final int batchSize;
    private final Duration ackTimeout;
    private final Duration claimLease;

    public OutboxRelay(
            OutboxEventRepository outboxRepository,
            KafkaTemplate<String, String> kafkaTemplate,
            ObjectMapper objectMapper,
            Clock clock,
            PlatformTransactionManager transactionManager,
            @Value("${paysim.outbox.relay.batch-size:50}") int batchSize,
            @Value("${paysim.outbox.relay.ack-timeout:PT5S}") Duration ackTimeout,
            @Value("${paysim.outbox.relay.claim-lease:PT30S}") Duration claimLease) {
        this.outboxRepository = Objects.requireNonNull(outboxRepository, "outboxRepository");
        this.kafkaTemplate = Objects.requireNonNull(kafkaTemplate, "kafkaTemplate");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        if (batchSize < 1) {
            throw new IllegalArgumentException("batch-size must be positive");
        }
        this.batchSize = batchSize;
        this.ackTimeout = Objects.requireNonNull(ackTimeout, "ackTimeout");
        if (ackTimeout.isNegative() || ackTimeout.isZero()) {
            throw new IllegalArgumentException("ack-timeout must be positive");
        }
        this.claimLease = Objects.requireNonNull(claimLease, "claimLease");
        if (claimLease.isNegative() || claimLease.isZero()) {
            throw new IllegalArgumentException("claim-lease must be positive");
        }
    }

    /** Publica um lote de cabeças elegíveis; retorna quantos foram confirmados e marcados. */
    public int publishBatch() {
        UUID claimToken = UUID.randomUUID();
        List<OutboxEvent> claimed = claim(claimToken);
        if (claimed.isEmpty()) {
            return 0;
        }

        int published = 0;
        for (OutboxEvent event : claimed) {
            try {
                publish(event);
                if (markPublished(event.getId(), claimToken)) {
                    published++;
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                recordFailure(event.getId(), claimToken, "interrupted");
                break;
            } catch (Exception ex) {
                recordFailure(event.getId(), claimToken, describe(ex));
            }
        }
        return published;
    }

    private List<OutboxEvent> claim(UUID claimToken) {
        return transactionTemplate.execute(status -> {
            Instant now = clock.instant();
            List<Long> ids = outboxRepository.findEligibleHeadIdsForUpdate(
                    now.minus(claimLease), batchSize);
            if (ids.isEmpty()) {
                return List.of();
            }
            outboxRepository.claim(ids, claimToken, now);
            return outboxRepository.findByClaimTokenAndPublishedAtIsNullOrderByIdAsc(claimToken);
        });
    }

    private void publish(OutboxEvent event) throws Exception {
        String value = objectMapper.writeValueAsString(event.getPayload());
        String topic = PaymentEventRecorder.AUTHORIZATION_REQUESTED.equals(event.getEventType())
                ? PaymentKafkaTopicsConfiguration.AUTHORIZATION_REQUESTS_TOPIC
                : PaymentKafkaTopicsConfiguration.EVENTS_TOPIC;
        kafkaTemplate
                .send(topic,
                        event.getAggregateId().toString(), value)
                .get(ackTimeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    private boolean markPublished(Long eventId, UUID claimToken) {
        Integer updated = transactionTemplate.execute(status ->
                outboxRepository.markPublished(eventId, claimToken, clock.instant()));
        if (updated == null || updated != 1) {
            log.warn("Outbox event {} was already claimed/published by another relay "
                    + "after broker ACK; a duplicate may be delivered", eventId);
            return false;
        }
        return true;
    }

    private void recordFailure(Long eventId, UUID claimToken, String error) {
        Integer updated = transactionTemplate.execute(status ->
                outboxRepository.recordFailure(eventId, claimToken, truncate(error)));
        if (updated == null || updated != 1) {
            log.warn("Could not record failure for outbox event {}; "
                    + "it remains eligible after the claim lease", eventId);
        }
    }

    private String describe(Exception ex) {
        Throwable cause = ex instanceof ExecutionException && ex.getCause() != null
                ? ex.getCause()
                : ex;
        if (cause instanceof TimeoutException) {
            return "ack_timeout after " + ackTimeout;
        }
        String message = cause.getMessage();
        String name = cause.getClass().getSimpleName();
        return message == null || message.isBlank() ? name : name + ": " + message;
    }

    private static String truncate(String error) {
        if (error == null || error.isBlank()) {
            return "unknown_error";
        }
        return error.length() <= MAX_ERROR_LENGTH ? error : error.substring(0, MAX_ERROR_LENGTH);
    }
}
