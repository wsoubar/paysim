package com.paysim.payments.infrastructure.kafka;

import java.util.UUID;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.apache.kafka.clients.consumer.ConsumerRecord;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.paysim.payments.application.PaymentApplicationService;
import com.paysim.payments.application.PaymentEventRecorder;

/** Consome comandos de autorização publicados pelo outbox. */
@Component
@ConditionalOnProperty(name = "paysim.kafka.authorization-listener.enabled", havingValue = "true", matchIfMissing = true)
public class PaymentAuthorizationRequestListener {

    private final ObjectMapper objectMapper;
    private final PaymentApplicationService paymentApplicationService;

    public PaymentAuthorizationRequestListener(
            ObjectMapper objectMapper, PaymentApplicationService paymentApplicationService) {
        this.objectMapper = objectMapper;
        this.paymentApplicationService = paymentApplicationService;
    }

    @KafkaListener(topics = PaymentKafkaTopicsConfiguration.AUTHORIZATION_REQUESTS_TOPIC,
            groupId = "payments-authorization")
    public void consume(ConsumerRecord<String, String> record) {
        AuthorizationRequest request = parse(record);
        if (!paymentApplicationService.authorizePending(request.paymentId(), request.eventId())) {
            throw new IllegalStateException(
                    "Authorization outcome is indeterminate for event " + request.eventId());
        }
    }

    private AuthorizationRequest parse(ConsumerRecord<String, String> record) {
        try {
            JsonNode envelope = objectMapper.readTree(record.value());
            if (envelope == null || envelope.path("schema_version").asInt(-1) != 1
                    || !PaymentEventRecorder.AUTHORIZATION_REQUESTED.equals(
                            envelope.path("event_type").asText())) {
                throw new InvalidAuthorizationRequestException(
                        "Unsupported authorization request envelope");
            }
            UUID aggregateId = UUID.fromString(envelope.path("aggregate_id").asText());
            UUID paymentId = UUID.fromString(
                    envelope.path("data").path("payment_id").asText());
            UUID eventId = UUID.fromString(envelope.path("event_id").asText());
            if (!aggregateId.equals(paymentId) || record.key() == null
                    || !aggregateId.toString().equals(record.key())) {
                throw new InvalidAuthorizationRequestException(
                        "Kafka key, aggregate_id and data.payment_id must match");
            }
            return new AuthorizationRequest(paymentId, eventId);
        } catch (InvalidAuthorizationRequestException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new InvalidAuthorizationRequestException(
                    "Malformed authorization request envelope", ex);
        }
    }

    private record AuthorizationRequest(UUID paymentId, UUID eventId) {
    }
}
