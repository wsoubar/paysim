package com.paysim.payments;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.paysim.AbstractIntegrationTest;
import com.paysim.support.TestHttpClient;

import static org.assertj.core.api.Assertions.assertThat;

class PaymentApiIntegrationTest extends AbstractIntegrationTest {

    @Test
    void createsPendingPaymentScopedToTheAuthenticatedMerchant() {
        CreatedMerchant merchant = createMerchant("Loja Pagamentos");

        TestHttpClient.Response created = api.post(
                "/v1/payments",
                paymentBody(12_990, "tok_abc123"),
                idempotentHeaders(merchant.apiKey(), "create-1"));

        assertThat(created.status()).as(created.body()).isEqualTo(201);
        assertThat(created.json().get("status").asText()).isEqualTo("PENDING");
        assertThat(created.json().get("amount_cents").asLong()).isEqualTo(12_990);
        assertThat(created.json().get("currency").asText()).isEqualTo("BRL");
        assertThat(created.json().get("method").asText()).isEqualTo("CARD");
        assertThat(created.json().get("payment_token").asText()).isEqualTo("tok_abc123");
        assertThat(created.json().get("merchant_id").asText()).isEqualTo(merchant.id().toString());
        assertThat(created.header("Location")).endsWith(created.json().get("id").asText());

        String paymentId = created.json().get("id").asText();

        TestHttpClient.Response fetched = api.get(
                "/v1/payments/" + paymentId, merchantHeaders(merchant.apiKey()));
        assertThat(fetched.status()).isEqualTo(200);
        assertThat(fetched.json().get("id").asText()).isEqualTo(paymentId);

        Integer history = jdbcTemplate.queryForObject(
                "select count(*) from payment_status_history where payment_id = ?",
                Integer.class,
                UUID.fromString(paymentId));
        assertThat(history).isEqualTo(1);

        Map<String, Object> first = jdbcTemplate.queryForMap(
                "select from_status, to_status, reason from payment_status_history "
                        + "where payment_id = ? order by id limit 1",
                UUID.fromString(paymentId));
        assertThat(first.get("from_status")).isNull();
        assertThat(first.get("to_status")).isEqualTo("PENDING");
        assertThat(first.get("reason")).isEqualTo("payment_created");
    }

    @Test
    void doesNotExposeAnotherMerchantsPayment() {
        CreatedMerchant owner = createMerchant("Dono");
        CreatedMerchant intruder = createMerchant("Intruso");

        TestHttpClient.Response created = api.post(
                "/v1/payments",
                paymentBody(5_000, "tok_owner"),
                idempotentHeaders(owner.apiKey(), "owner-1"));
        String paymentId = created.json().get("id").asText();

        TestHttpClient.Response get = api.get(
                "/v1/payments/" + paymentId, merchantHeaders(intruder.apiKey()));
        assertThat(get.status()).isEqualTo(404);
        assertThat(get.json().get("code").asText()).isEqualTo("payment_not_found");

        TestHttpClient.Response list = api.get(
                "/v1/payments", merchantHeaders(intruder.apiKey()));
        assertThat(list.status()).isEqualTo(200);
        assertThat(list.json().get("items")).isEmpty();
    }

    @Test
    void listsOnlyOwnPaymentsWithPaginationAndFilters() {
        CreatedMerchant merchant = createMerchant("Loja Listagem");
        CreatedMerchant other = createMerchant("Loja Listagem Outra");

        String firstId = createPayment(merchant, "list-1", 1_000);
        createPayment(merchant, "list-2", 2_000);
        createPayment(merchant, "list-3", 3_000);
        createPayment(other, "list-other", 4_000);

        TestHttpClient.Response page0 = api.get(
                "/v1/payments?page=0&size=2", merchantHeaders(merchant.apiKey()));
        assertThat(page0.status()).as(page0.body()).isEqualTo(200);
        assertThat(page0.json().get("items")).hasSize(2);
        assertThat(page0.json().get("total_elements").asLong()).isEqualTo(3);
        assertThat(page0.json().get("total_pages").asInt()).isEqualTo(2);
        assertThat(page0.json().get("has_next").asBoolean()).isTrue();

        TestHttpClient.Response page1 = api.get(
                "/v1/payments?page=1&size=2", merchantHeaders(merchant.apiKey()));
        assertThat(page1.json().get("items")).hasSize(1);
        assertThat(page1.json().get("has_next").asBoolean()).isFalse();

        TestHttpClient.Response filtered = api.get(
                "/v1/payments?status=AUTHORIZED", merchantHeaders(merchant.apiKey()));
        assertThat(filtered.json().get("total_elements").asLong()).isZero();

        api.post(
                "/v1/admin/payments/" + firstId + "/transitions",
                "{\"status\":\"AUTHORIZED\",\"reason\":\"test filter\"}",
                adminHeaders());

        TestHttpClient.Response authorized = api.get(
                "/v1/payments?status=AUTHORIZED", merchantHeaders(merchant.apiKey()));
        assertThat(authorized.json().get("total_elements").asLong()).isEqualTo(1);
        assertThat(authorized.json().get("items").get(0).get("id").asText())
                .isEqualTo(firstId);

        TestHttpClient.Response future = api.get(
                "/v1/payments?from=" + Instant.now().plusSeconds(3600),
                merchantHeaders(merchant.apiKey()));
        assertThat(future.json().get("total_elements").asLong()).isZero();

        TestHttpClient.Response past = api.get(
                "/v1/payments?to=" + Instant.now().minusSeconds(3600),
                merchantHeaders(merchant.apiKey()));
        assertThat(past.json().get("total_elements").asLong()).isZero();
    }

    @Test
    void rejectsInvalidPaymentPayloadsWithClearMessages() {
        CreatedMerchant merchant = createMerchant("Loja Validação");

        assertValidationError(merchant, "invalid-1", paymentBody(0, "tok_abc123"), "amount_cents");
        assertValidationError(merchant, "invalid-2", paymentBody(1_000_000_001, "tok_abc123"), "amount_cents");
        assertValidationError(
                merchant,
                "invalid-3",
                paymentBody(100, "tok_abc123").replace("\"BRL\"", "\"USD\""),
                "currency");
        assertValidationError(
                merchant,
                "invalid-4",
                paymentBody(100, "tok_abc123").replace("\"CARD\"", "\"PIX\""),
                "method");
        assertValidationError(
                merchant,
                "invalid-5",
                paymentBody(100, "4111111111111111"),
                "payment_token");

        Integer payments = jdbcTemplate.queryForObject(
                "select count(*) from payment where merchant_id = ?",
                Integer.class,
                merchant.id());
        assertThat(payments).isZero();
    }

    @Test
    void requiresIdempotencyKeyWithAValidFormat() {
        CreatedMerchant merchant = createMerchant("Loja Chave");

        TestHttpClient.Response missing = api.post(
                "/v1/payments",
                paymentBody(100, "tok_abc123"),
                merchantHeaders(merchant.apiKey()));
        assertThat(missing.status()).isEqualTo(400);
        assertThat(missing.json().get("code").asText()).isEqualTo("missing_idempotency_key");

        TestHttpClient.Response invalid = api.post(
                "/v1/payments",
                paymentBody(100, "tok_abc123"),
                idempotentHeaders(merchant.apiKey(), "chave com espaço"));
        assertThat(invalid.status()).isEqualTo(400);
        assertThat(invalid.json().get("code").asText()).isEqualTo("invalid_idempotency_key");
    }

    @Test
    void rejectsMissingOrInvalidMerchantApiKey() {
        TestHttpClient.Response missing = api.get("/v1/payments", Map.of());
        assertThat(missing.status()).isEqualTo(401);
        assertThat(missing.json().get("code").asText()).isEqualTo("unauthorized");

        TestHttpClient.Response wrong = api.get(
                "/v1/payments", Map.of("Authorization", "Bearer wrong"));
        assertThat(wrong.status()).isEqualTo(401);

        TestHttpClient.Response wrongScheme = api.get(
                "/v1/payments", Map.of("Authorization", "Basic abc"));
        assertThat(wrongScheme.status()).isEqualTo(401);

        CreatedMerchant merchant = createMerchant("Loja Inativa");
        jdbcTemplate.update(
                "update merchant set active = false where id = ?", merchant.id());

        TestHttpClient.Response inactive = api.get(
                "/v1/payments", merchantHeaders(merchant.apiKey()));
        assertThat(inactive.status()).isEqualTo(401);
    }

    @Test
    void validatesPaginationBounds() {
        CreatedMerchant merchant = createMerchant("Loja Paginação");

        TestHttpClient.Response negativePage = api.get(
                "/v1/payments?page=-1", merchantHeaders(merchant.apiKey()));
        assertThat(negativePage.status()).isEqualTo(400);
        assertThat(negativePage.json().get("code").asText()).isEqualTo("invalid_pagination");

        TestHttpClient.Response tooLarge = api.get(
                "/v1/payments?size=101", merchantHeaders(merchant.apiKey()));
        assertThat(tooLarge.status()).isEqualTo(400);
    }

    private String createPayment(CreatedMerchant merchant, String key, long amount) {
        TestHttpClient.Response response = api.post(
                "/v1/payments",
                paymentBody(amount, "tok_" + key.replace('-', '_')),
                idempotentHeaders(merchant.apiKey(), key));
        assertThat(response.status()).as(response.body()).isEqualTo(201);
        return response.json().get("id").asText();
    }

    private void assertValidationError(
            CreatedMerchant merchant, String key, String body, String expectedField) {
        TestHttpClient.Response response = api.post(
                "/v1/payments", body, idempotentHeaders(merchant.apiKey(), key));

        assertThat(response.status()).as(response.body()).isEqualTo(400);
        assertThat(response.json().get("code").asText()).isEqualTo("validation_error");
        assertThat(response.json().get("errors"))
                .anySatisfy(error -> assertThat(error.get("field").asText())
                        .isEqualTo(expectedField));
    }
}
