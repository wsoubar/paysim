package com.paysim.payments.application;

import java.time.Instant;
import java.util.UUID;

import org.springframework.stereotype.Service;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.paysim.shared.error.ApiException;

/** Valida envelope e delega processamento transacional do evento. */
@Service
public class PspWebhookService {
    private final PaymentApplicationService payments;
    private final ObjectMapper mapper;

    public PspWebhookService(PaymentApplicationService payments, ObjectMapper mapper) {
        this.payments = payments;
        this.mapper = mapper;
    }

    public void accept(byte[] rawBody) {
        final JsonNode event;
        try {
            event = mapper.readTree(rawBody);
        } catch (RuntimeException ex) {
            throw ApiException.badRequest("invalid_psp_webhook", "Invalid PSP webhook envelope.");
        }
        final UUID eventId;
        final UUID paymentId;
        final String type;
        final Instant occurredAt;
        final String status;
        final String reference;
        final String currency;
        final long amount;
        final String declineCode;
        final String payload;
        try {
            eventId = UUID.fromString(event.required("event_id").asText());
            type = event.required("event_type").asText();
            occurredAt = Instant.parse(event.required("occurred_at").asText());
            if (event.required("schema_version").asInt() != 1
                    || !java.util.Set.of("payment.authorized", "payment.declined",
                            "payment.captured", "payment.canceled").contains(type)) {
                throw new IllegalArgumentException("Unsupported PSP event");
            }
            JsonNode data = event.required("data");
            paymentId = UUID.fromString(data.required("payment_id").asText());
            status = data.required("status").asText();
            reference = data.required("psp_reference").asText();
            currency = data.required("currency").asText();
            amount = data.required("amount_cents").longValue();
            if (!data.required("status").isTextual()
                    || !data.required("amount_cents").canConvertToLong()
                    || !data.required("currency").isTextual()) {
                throw new IllegalArgumentException("Invalid PSP event data");
            }
            JsonNode decline = data.get("decline_code");
            declineCode = decline == null || decline.isNull() ? null : decline.asText();
            payload = mapper.writeValueAsString(event);
        } catch (RuntimeException ex) {
            throw ApiException.badRequest("invalid_psp_webhook", "Invalid PSP webhook envelope.");
        }
        payments.applyPspWebhook(eventId, paymentId, type, occurredAt,
                reference, amount, currency, status, declineCode, payload);
    }
}
