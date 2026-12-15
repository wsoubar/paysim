package com.paysim.payments;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;

import com.paysim.AbstractIntegrationTest;
import com.paysim.support.TestHttpClient;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;

class PaymentCaptureCancelIntegrationTest extends AbstractIntegrationTest {

    @Test
    void capturesAuthorizedPaymentAndReplaysWithTheSameKey() {
        CreatedMerchant merchant = createMerchant("Loja Captura");
        String paymentId = createAuthorized(merchant, "capture-1");

        TestHttpClient.Response first = api.post(
                "/v1/payments/" + paymentId + "/capture",
                "{}",
                idempotentHeaders(merchant.apiKey(), "cap-key-1"));
        assertThat(first.status()).as(first.body()).isEqualTo(200);
        assertThat(first.json().get("status").asText()).isEqualTo("CAPTURED");

        TestHttpClient.Response replay = api.post(
                "/v1/payments/" + paymentId + "/capture",
                "{}",
                idempotentHeaders(merchant.apiKey(), "cap-key-1"));
        assertThat(replay.status()).isEqualTo(200);
        assertThat(replay.header("Idempotent-Replayed")).isEqualTo("true");
        assertThat(replay.json().get("status").asText()).isEqualTo("CAPTURED");

        PSP.verify(1, postRequestedFor(urlPathMatching(
                "/psp/v1/authorizations/[^/]+/captures")));

        List<Map<String, Object>> attempts = jdbcTemplate.queryForList(
                "select operation, outcome from payment_attempt where payment_id = ? order by id",
                UUID.fromString(paymentId));
        assertThat(attempts).extracting(row -> row.get("operation"))
                .containsExactly("AUTHORIZE", "CAPTURE");
    }

    @Test
    void captureRejectsNonAuthorizedPaymentsLocally() {
        CreatedMerchant merchant = createMerchant("Loja Captura Inválida");

        PSP.stubFor(post(urlEqualTo("/psp/v1/authorizations"))
                .atPriority(1)
                .willReturn(json(201, authorizationBody("DECLINED", "insufficient_funds"))));
        TestHttpClient.Response declined = api.post(
                "/v1/payments",
                paymentBody(1_005, "tok_declined_cap"),
                idempotentHeaders(merchant.apiKey(), "cap-declined"));
        authorizePayment(declined);
        String declinedId = declined.json().get("id").asText();

        TestHttpClient.Response response = api.post(
                "/v1/payments/" + declinedId + "/capture",
                "{}",
                idempotentHeaders(merchant.apiKey(), "cap-key-declined"));
        assertThat(response.status()).as(response.body()).isEqualTo(409);
        assertThat(response.json().get("code").asText()).isEqualTo("invalid_transition");

        PSP.verify(0, postRequestedFor(urlPathMatching(
                "/psp/v1/authorizations/[^/]+/captures")));
    }

    @Test
    void captureMapsPspRejectionTo422() {
        CreatedMerchant merchant = createMerchant("Loja Captura Rejeitada");
        String paymentId = createAuthorized(merchant, "capture-422");

        PSP.stubFor(post(urlPathMatching("/psp/v1/authorizations/[^/]+/captures"))
                .atPriority(1)
                .willReturn(aResponse().withStatus(409)));

        TestHttpClient.Response response = api.post(
                "/v1/payments/" + paymentId + "/capture",
                "{}",
                idempotentHeaders(merchant.apiKey(), "cap-key-422"));
        assertThat(response.status()).as(response.body()).isEqualTo(422);
        assertThat(response.json().get("code").asText()).isEqualTo("psp_rejected");

        TestHttpClient.Response fetched = api.get(
                "/v1/payments/" + paymentId, merchantHeaders(merchant.apiKey()));
        assertThat(fetched.json().get("status").asText()).isEqualTo("AUTHORIZED");
        assertThat(fetched.json().get("last_psp_error").asText()).isEqualTo("psp_http_409");
    }

    @Test
    void captureUnknownKeepsAuthorizedAndReconcileResolves() {
        CreatedMerchant merchant = createMerchant("Loja Captura Timeout");
        String paymentId = createAuthorized(merchant, "capture-timeout");

        PSP.stubFor(post(urlPathMatching("/psp/v1/authorizations/[^/]+/captures"))
                .atPriority(1)
                .willReturn(json(200, authorizationBody("CAPTURED", null))
                        .withFixedDelay(600)));

        TestHttpClient.Response response = api.post(
                "/v1/payments/" + paymentId + "/capture",
                "{}",
                idempotentHeaders(merchant.apiKey(), "cap-key-timeout"));
        assertThat(response.status()).as(response.body()).isEqualTo(202);
        assertThat(response.json().get("status").asText()).isEqualTo("AUTHORIZED");
        assertThat(response.json().get("last_psp_error").asText()).isEqualTo("psp_timeout");

        PSP.stubFor(get(urlPathMatching("/psp/v1/authorizations/by-reference/.*"))
                .atPriority(1)
                .willReturn(json(200, authorizationBody("CAPTURED", null))));

        TestHttpClient.Response reconciled = api.post(
                "/v1/admin/payments/" + paymentId + "/reconcile",
                "{}",
                adminHeaders());
        assertThat(reconciled.status()).as(reconciled.body()).isEqualTo(200);
        assertThat(reconciled.json().get("reconciled").asBoolean()).isTrue();
        assertThat(reconciled.json().get("payment").get("status").asText())
                .isEqualTo("CAPTURED");
    }

    @Test
    void captureRequiresIdempotencyKeyAndOwnership() {
        CreatedMerchant merchant = createMerchant("Loja Captura Dono");
        CreatedMerchant intruder = createMerchant("Loja Intrusa");
        String paymentId = createAuthorized(merchant, "capture-owner");

        TestHttpClient.Response missing = api.post(
                "/v1/payments/" + paymentId + "/capture",
                "{}",
                merchantHeaders(merchant.apiKey()));
        assertThat(missing.status()).isEqualTo(400);
        assertThat(missing.json().get("code").asText()).isEqualTo("missing_idempotency_key");

        TestHttpClient.Response notOwned = api.post(
                "/v1/payments/" + paymentId + "/capture",
                "{}",
                idempotentHeaders(intruder.apiKey(), "cap-key-intruder"));
        assertThat(notOwned.status()).isEqualTo(404);
        assertThat(notOwned.json().get("code").asText()).isEqualTo("payment_not_found");
    }

    @Test
    void sameClientKeyCanBeReusedAcrossCreateCaptureAndCancel() {
        CreatedMerchant merchant = createMerchant("Loja Mesma Chave");
        String key = "shared-op-key";

        TestHttpClient.Response created = api.post(
                "/v1/payments",
                paymentBody(1_000, "tok_shared_op"),
                idempotentHeaders(merchant.apiKey(), key));
        authorizePayment(created);
        String paymentId = created.json().get("id").asText();

        TestHttpClient.Response captured = api.post(
                "/v1/payments/" + paymentId + "/capture",
                "{}",
                idempotentHeaders(merchant.apiKey(), key));
        assertThat(captured.status()).as(captured.body()).isEqualTo(200);
        assertThat(captured.json().get("status").asText()).isEqualTo("CAPTURED");
    }

    @Test
    void cancelAuthorizedPaymentThroughThePsp() {
        CreatedMerchant merchant = createMerchant("Loja Cancelamento");
        String paymentId = createAuthorized(merchant, "cancel-1");

        TestHttpClient.Response canceled = api.post(
                "/v1/payments/" + paymentId + "/cancel",
                "{\"reason\":\"Cliente desistiu\"}",
                idempotentHeaders(merchant.apiKey(), "cancel-key-1"));
        assertThat(canceled.status()).as(canceled.body()).isEqualTo(200);
        assertThat(canceled.json().get("status").asText()).isEqualTo("CANCELED");

        TestHttpClient.Response replay = api.post(
                "/v1/payments/" + paymentId + "/cancel",
                "{\"reason\":\"Cliente desistiu\"}",
                idempotentHeaders(merchant.apiKey(), "cancel-key-1"));
        assertThat(replay.status()).isEqualTo(200);
        assertThat(replay.header("Idempotent-Replayed")).isEqualTo("true");

        PSP.verify(1, postRequestedFor(urlPathMatching(
                "/psp/v1/authorizations/[^/]+/cancellations")));
    }

    @Test
    void cancelPendingWithoutPspReferenceWaitsForAuthorizationResolution() {
        CreatedMerchant merchant = createMerchant("Loja Cancel Local");

        TestHttpClient.Response created = api.post(
                "/v1/payments",
                paymentBody(1_000, "tok_timeout_cancel"),
                idempotentHeaders(merchant.apiKey(), "cancel-local-create"));
        String paymentId = created.json().get("id").asText();
        assertThat(created.status()).isEqualTo(202);
        assertThat(created.json().get("status").asText()).isEqualTo("PENDING");
        assertThat(created.json().get("psp_reference").isNull()).isTrue();

        TestHttpClient.Response canceled = api.post(
                "/v1/payments/" + paymentId + "/cancel",
                "{}",
                idempotentHeaders(merchant.apiKey(), "cancel-local-key"));
        assertThat(canceled.status()).as(canceled.body()).isEqualTo(409);
        assertThat(canceled.json().get("code").asText()).isEqualTo("authorization_in_progress");
        assertThat(jdbcTemplate.queryForObject(
                "select status from payment where id = ?", String.class, UUID.fromString(paymentId)))
                .isEqualTo("PENDING");
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from payment_status_history where payment_id = ? and to_status = 'CANCELED'",
                Integer.class, UUID.fromString(paymentId))).isZero();

        PSP.verify(0, postRequestedFor(urlEqualTo("/psp/v1/authorizations")));
        PSP.verify(0, postRequestedFor(urlPathMatching(
                "/psp/v1/authorizations/[^/]+/cancellations")));
    }

    @Test
    void cancelRejectsTerminalPayments() {
        CreatedMerchant merchant = createMerchant("Loja Cancel Terminal");

        PSP.stubFor(post(urlEqualTo("/psp/v1/authorizations"))
                .atPriority(1)
                .willReturn(json(201, authorizationBody("DECLINED", "insufficient_funds"))));
        TestHttpClient.Response declined = api.post(
                "/v1/payments",
                paymentBody(1_005, "tok_declined_cancel"),
                idempotentHeaders(merchant.apiKey(), "cancel-declined"));
        authorizePayment(declined);
        String declinedId = declined.json().get("id").asText();

        TestHttpClient.Response response = api.post(
                "/v1/payments/" + declinedId + "/cancel",
                "{}",
                idempotentHeaders(merchant.apiKey(), "cancel-key-declined"));
        assertThat(response.status()).as(response.body()).isEqualTo(409);
        assertThat(response.json().get("code").asText()).isEqualTo("invalid_transition");
    }

    @Test
    void concurrentCapturesResultInOneCapture() throws Exception {
        CreatedMerchant merchant = createMerchant("Loja Captura Concorrente");
        String paymentId = createAuthorized(merchant, "capture-race");

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);

        try {
            Future<TestHttpClient.Response> first = executor.submit(() -> {
                ready.countDown();
                start.await();
                return api.post(
                        "/v1/payments/" + paymentId + "/capture",
                        "{}",
                        idempotentHeaders(merchant.apiKey(), "cap-race-a"));
            });
            Future<TestHttpClient.Response> second = executor.submit(() -> {
                ready.countDown();
                start.await();
                return api.post(
                        "/v1/payments/" + paymentId + "/capture",
                        "{}",
                        idempotentHeaders(merchant.apiKey(), "cap-race-b"));
            });

            ready.await();
            start.countDown();

            List<TestHttpClient.Response> responses = List.of(first.get(), second.get());
            assertThat(responses).extracting(TestHttpClient.Response::status)
                    .containsExactlyInAnyOrder(200, 200);

            String status = jdbcTemplate.queryForObject(
                    "select status from payment where id = ?",
                    String.class,
                    UUID.fromString(paymentId));
            assertThat(status).isEqualTo("CAPTURED");

            Integer captures = jdbcTemplate.queryForObject(
                    "select count(*) from payment_status_history "
                            + "where payment_id = ? and to_status = 'CAPTURED'",
                    Integer.class,
                    UUID.fromString(paymentId));
            assertThat(captures).isEqualTo(1);

            // O PSP recebe a mesma chave derivada do pagamento nas duas tentativas.
            PSP.verify(2, postRequestedFor(urlPathMatching(
                    "/psp/v1/authorizations/[^/]+/captures"))
                    .withHeader("Idempotency-Key", equalTo("capture-" + paymentId)));
        } finally {
            executor.shutdownNow();
        }
    }

    private String createAuthorized(CreatedMerchant merchant, String key) {
        TestHttpClient.Response created = api.post(
                "/v1/payments",
                paymentBody(1_000, "tok_" + key.replace('-', '_')),
                idempotentHeaders(merchant.apiKey(), key));
        authorizePayment(created);
        return created.json().get("id").asText();
    }
}
