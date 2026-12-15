package com.paysim.payments;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

import com.paysim.AbstractIntegrationTest;
import com.paysim.support.TestHttpClient;

import static org.assertj.core.api.Assertions.assertThat;

@TestPropertySource(properties = "paysim.psp.webhook-secret=test-psp-secret")
class PspWebhookIntegrationTest extends AbstractIntegrationTest {
    private static final String SECRET = "test-psp-secret";

    @Test
    void verifiesRawSignatureTimestampDeduplicatesAndAppliesTransition() throws Exception {
        CreatedMerchant merchant = createMerchant("PSP callback");
        TestHttpClient.Response created = api.post("/v1/payments",
                paymentBody(1_000, "tok_psp_webhook"),
                idempotentHeaders(merchant.apiKey(), "psp-webhook-create"));
        UUID paymentId = UUID.fromString(created.json().get("id").asText());
        UUID eventId = UUID.randomUUID();
        String body = envelope(eventId, paymentId, "payment.authorized", "AUTHORIZED");
        long timestamp = Instant.now().getEpochSecond();

        assertThat(send(body + " ", timestamp, sign(timestamp, body)).status()).isEqualTo(401);
        assertThat(send(body, timestamp - 301, sign(timestamp - 301, body)).status()).isEqualTo(401);
        assertThat(send(body, timestamp, "v1=" + "0".repeat(64)).status()).isEqualTo(401);

        TestHttpClient.Response accepted = send(body, timestamp, sign(timestamp, body));
        assertThat(accepted.status()).isEqualTo(200);
        assertThat(jdbcTemplate.queryForObject("select status from payment where id = ?",
                String.class, paymentId)).isEqualTo("AUTHORIZED");
        assertThat(jdbcTemplate.queryForObject("select count(*) from outbox_event where aggregate_id = ? and event_type = 'payment.authorized'",
                Integer.class, paymentId)).isEqualTo(1);
        assertThat(send(body, timestamp, sign(timestamp, body)).status()).isEqualTo(200);
        assertThat(jdbcTemplate.queryForObject("select count(*) from payment_psp_webhook_inbox where event_id = ?",
                Integer.class, eventId)).isEqualTo(1);

        UUID lateId = UUID.randomUUID();
        String late = envelope(lateId, paymentId, "payment.declined", "DECLINED");
        assertThat(send(late, timestamp, sign(timestamp, late)).status()).isEqualTo(200);
        assertThat(jdbcTemplate.queryForObject("select status from payment where id = ?",
                String.class, paymentId)).isEqualTo("AUTHORIZED");
    }

    @Test
    void rollsBackInboxWhenPaymentDoesNotMatchEnvelope() throws Exception {
        CreatedMerchant merchant = createMerchant("PSP callback mismatch");
        TestHttpClient.Response created = api.post("/v1/payments", paymentBody(1_000, "tok_mismatch"),
                idempotentHeaders(merchant.apiKey(), "psp-webhook-mismatch"));
        UUID paymentId = UUID.fromString(created.json().get("id").asText());
        UUID eventId = UUID.randomUUID();
        String body = envelope(eventId, paymentId, "payment.authorized", "AUTHORIZED")
                .replace("1000", "1001");
        long timestamp = Instant.now().getEpochSecond();
        assertThat(send(body, timestamp, sign(timestamp, body)).status()).isGreaterThanOrEqualTo(400);
        assertThat(jdbcTemplate.queryForObject("select count(*) from payment_psp_webhook_inbox where event_id = ?",
                Integer.class, eventId)).isZero();
        assertThat(jdbcTemplate.queryForObject("select status from payment where id = ?",
                String.class, paymentId)).isEqualTo("PENDING");
    }

    private String envelope(UUID eventId, UUID paymentId, String type, String status) {
        return "{\"event_id\":\"" + eventId + "\",\"event_type\":\"" + type
                + "\",\"occurred_at\":\"" + Instant.now() + "\",\"schema_version\":1,\"data\":{"
                + "\"payment_id\":\"" + paymentId + "\",\"psp_reference\":\"psp_webhook_ref\","
                + "\"status\":\"" + status + "\",\"amount_cents\":1000,\"currency\":\"BRL\"}}";
    }

    private TestHttpClient.Response send(String body, long timestamp, String signature) {
        return api.post("/v1/webhooks/psp", body, Map.of(
                "X-PSP-Timestamp", Long.toString(timestamp), "X-PSP-Signature", signature));
    }

    private String sign(long timestamp, String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "v1=" + HexFormat.of().formatHex(mac.doFinal(
                (timestamp + "." + body).getBytes(StandardCharsets.UTF_8)));
    }
}
