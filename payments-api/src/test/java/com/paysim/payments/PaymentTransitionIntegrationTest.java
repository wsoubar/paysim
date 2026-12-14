package com.paysim.payments;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.paysim.AbstractIntegrationTest;
import com.paysim.support.TestHttpClient;

import static org.assertj.core.api.Assertions.assertThat;

class PaymentTransitionIntegrationTest extends AbstractIntegrationTest {

    @Test
    void appliesValidTransitionsAndRecordsHistory() {
        CreatedMerchant merchant = createMerchant("Loja Transições");
        String paymentId = createPayment(merchant, "transition-1");

        assertTransition(merchant, paymentId, "AUTHORIZED", "approved", 200, "AUTHORIZED");
        assertTransition(merchant, paymentId, "CAPTURED", "captured", 200, "CAPTURED");
        assertTransition(merchant, paymentId, "SETTLED", "settled", 200, "SETTLED");

        List<Map<String, Object>> history = jdbcTemplate.queryForList(
                "select from_status, to_status, reason from payment_status_history "
                        + "where payment_id = ? order by id",
                UUID.fromString(paymentId));

        assertThat(history).hasSize(4);
        assertThat(history.get(0))
                .containsEntry("from_status", null)
                .containsEntry("to_status", "PENDING")
                .containsEntry("reason", "payment_created");
        assertThat(history.get(1))
                .containsEntry("from_status", "PENDING")
                .containsEntry("to_status", "AUTHORIZED")
                .containsEntry("reason", "approved");
        assertThat(history.get(2))
                .containsEntry("from_status", "AUTHORIZED")
                .containsEntry("to_status", "CAPTURED");
        assertThat(history.get(3))
                .containsEntry("from_status", "CAPTURED")
                .containsEntry("to_status", "SETTLED");

        TestHttpClient.Response fetched = api.get(
                "/v1/payments/" + paymentId, merchantHeaders(merchant.apiKey()));
        assertThat(fetched.json().get("status").asText()).isEqualTo("SETTLED");
    }

    @Test
    void rejectsInvalidTransitionsWithoutChangingTheState() {
        CreatedMerchant merchant = createMerchant("Loja Transição Inválida");
        String paymentId = createPayment(merchant, "transition-invalid");

        assertTransition(merchant, paymentId, "CAPTURED", "skip", 409, "PENDING");
        assertTransition(merchant, paymentId, "REFUNDED", "skip", 409, "PENDING");
        assertTransition(merchant, paymentId, "SETTLED", "skip", 409, "PENDING");

        assertTransition(merchant, paymentId, "AUTHORIZED", null, 200, "AUTHORIZED");
        assertTransition(merchant, paymentId, "SETTLED", "skip", 409, "AUTHORIZED");
        assertTransition(merchant, paymentId, "REFUNDED", "skip", 409, "AUTHORIZED");

        assertTransition(merchant, paymentId, "CANCELED", "void", 200, "CANCELED");
        assertTransition(merchant, paymentId, "AUTHORIZED", "resurrect", 409, "CANCELED");
        assertTransition(merchant, paymentId, "CAPTURED", "resurrect", 409, "CANCELED");

        Integer history = jdbcTemplate.queryForObject(
                "select count(*) from payment_status_history where payment_id = ?",
                Integer.class,
                UUID.fromString(paymentId));
        assertThat(history).isEqualTo(3);
    }

    @Test
    void terminalStatesCannotTransition() {
        CreatedMerchant merchant = createMerchant("Loja Terminal");
        String paymentId = createPayment(merchant, "transition-terminal");

        assertTransition(merchant, paymentId, "DECLINED", "denied", 200, "DECLINED");

        for (String target : List.of(
                "PENDING", "AUTHORIZED", "CAPTURED", "SETTLED", "FAILED", "REFUNDED", "CANCELED")) {
            assertTransition(merchant, paymentId, target, "invalid", 409, "DECLINED");
        }
    }

    @Test
    void rejectsUnknownStatusAndMissingPayment() {
        CreatedMerchant merchant = createMerchant("Loja Status");
        String paymentId = createPayment(merchant, "transition-unknown");

        TestHttpClient.Response unknown = api.post(
                "/v1/admin/payments/" + paymentId + "/transitions",
                "{\"status\":\"BOGUS\"}",
                adminHeaders());
        assertThat(unknown.status()).isEqualTo(400);
        assertThat(unknown.json().get("code").asText()).isEqualTo("invalid_status");

        TestHttpClient.Response missing = api.post(
                "/v1/admin/payments/" + UUID.randomUUID() + "/transitions",
                "{\"status\":\"AUTHORIZED\"}",
                adminHeaders());
        assertThat(missing.status()).isEqualTo(404);
        assertThat(missing.json().get("code").asText()).isEqualTo("payment_not_found");
    }

    @Test
    void adminTransitionEndpointDoesNotAcceptMerchantOrMissingCredentials() {
        CreatedMerchant merchant = createMerchant("Loja Admin Transição");
        String paymentId = createPayment(merchant, "transition-auth");

        TestHttpClient.Response missing = api.post(
                "/v1/admin/payments/" + paymentId + "/transitions",
                "{\"status\":\"AUTHORIZED\"}",
                Map.of());
        assertThat(missing.status()).isEqualTo(401);

        TestHttpClient.Response merchantKey = api.post(
                "/v1/admin/payments/" + paymentId + "/transitions",
                "{\"status\":\"AUTHORIZED\"}",
                merchantHeaders(merchant.apiKey()));
        assertThat(merchantKey.status()).isEqualTo(401);

        TestHttpClient.Response stillPending = api.get(
                "/v1/payments/" + paymentId, merchantHeaders(merchant.apiKey()));
        assertThat(stillPending.json().get("status").asText()).isEqualTo("PENDING");
    }

    private String createPayment(CreatedMerchant merchant, String key) {
        TestHttpClient.Response response = api.post(
                "/v1/payments",
                paymentBody(3_500, "tok_" + key.replace('-', '_')),
                idempotentHeaders(merchant.apiKey(), key));
        assertThat(response.status()).as(response.body()).isEqualTo(201);
        return response.json().get("id").asText();
    }

    private void assertTransition(
            CreatedMerchant merchant,
            String paymentId,
            String target,
            String reason,
            int expectedStatus,
            String expectedPaymentStatus) {
        String body = reason == null
                ? "{\"status\":\"" + target + "\"}"
                : "{\"status\":\"" + target + "\",\"reason\":\"" + reason + "\"}";

        TestHttpClient.Response response = api.post(
                "/v1/admin/payments/" + paymentId + "/transitions", body, adminHeaders());

        assertThat(response.status()).as(response.body()).isEqualTo(expectedStatus);

        if (expectedStatus == 200) {
            assertThat(response.json().get("status").asText())
                    .isEqualTo(expectedPaymentStatus);
        } else {
            assertThat(response.json().get("code").asText()).isEqualTo("invalid_transition");
        }

        TestHttpClient.Response fetched = api.get(
                "/v1/payments/" + paymentId, merchantHeaders(merchant.apiKey()));
        assertThat(fetched.json().get("status").asText()).isEqualTo(expectedPaymentStatus);
    }
}
