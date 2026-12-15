package com.paysim.payments.application;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.paysim.payments.domain.OutboxEvent;
import com.paysim.payments.domain.OutboxEventRepository;
import com.paysim.payments.domain.Payment;
import com.paysim.payments.domain.PaymentStatus;

/**
 * Grava o evento de resultado de uma transição efetiva no outbox.
 *
 * <p>Deve ser invocado dentro da transação que aplica a transição (a mesma
 * que grava o histórico), para que commit e rollback afetem pagamento,
 * histórico e evento juntos. Apenas transições efetivas emitem evento;
 * resultados desconhecidos sem mudança de estado não emitem.</p>
 */
@Component
public class PaymentEventRecorder {

    public static final String AUTHORIZATION_REQUESTED = "payment.authorization_requested";

    static final int ENVELOPE_VERSION = 1;

    private static final String AGGREGATE_TYPE = "payment";

    private final OutboxEventRepository outboxRepository;

    public PaymentEventRecorder(OutboxEventRepository outboxRepository) {
        this.outboxRepository = outboxRepository;
    }

    public void recordTransition(
            Payment payment, PaymentStatus from, PaymentStatus to, String reason, Instant occurredAt) {
        String eventType = switch (to) {
            case AUTHORIZED -> "payment.authorized";
            case DECLINED -> "payment.declined";
            case FAILED -> "payment.failed";
            case CAPTURED -> "payment.captured";
            case CANCELED -> "payment.canceled";
            case PENDING, SETTLED, REFUNDED -> throw new IllegalStateException(
                    to + " has no result event in phase 3A");
        };

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("payment_id", payment.getId().toString());
        data.put("merchant_id", payment.getMerchantId().toString());
        data.put("status", to.name());
        data.put("previous_status", from.name());
        data.put("amount_cents", payment.getAmountCents());
        data.put("currency", payment.getCurrency().name());
        data.put("psp_reference", payment.getPspReference());
        data.put("decline_code", payment.getDeclineCode());
        data.put("reason", reason);

        record(payment.getId(), eventType, data, occurredAt);
    }

    /** Registra a solicitação de autorização, sem incluir credencial ou token PSP. */
    public void recordAuthorizationRequested(Payment payment, Instant occurredAt) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("payment_id", payment.getId().toString());
        data.put("merchant_id", payment.getMerchantId().toString());
        data.put("amount_cents", payment.getAmountCents());
        data.put("currency", payment.getCurrency().name());
        data.put("status", PaymentStatus.PENDING.name());
        record(payment.getId(), AUTHORIZATION_REQUESTED, data, occurredAt);
    }

    private void record(UUID paymentId, String eventType, Map<String, Object> data, Instant occurredAt) {
        UUID eventId = UUID.randomUUID();
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("event_id", eventId.toString());
        envelope.put("event_type", eventType);
        envelope.put("aggregate_type", AGGREGATE_TYPE);
        envelope.put("aggregate_id", paymentId.toString());
        envelope.put("occurred_at", occurredAt.toString());
        envelope.put("schema_version", ENVELOPE_VERSION);
        envelope.put("data", data);

        outboxRepository.save(OutboxEvent.pending(
                eventId, AGGREGATE_TYPE, paymentId, eventType,
                ENVELOPE_VERSION, envelope, occurredAt));
    }
}
