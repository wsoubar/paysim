package com.paysim.payments;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import org.junit.jupiter.api.Test;

import com.paysim.AbstractIntegrationTest;
import com.paysim.support.TestHttpClient;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;

class PaymentTransitionIntegrationTest extends AbstractIntegrationTest {

    @Test
    void creationAuthorizesApprovedPaymentsAndRecordsHistory() {
        CreatedMerchant merchant = createMerchant("Loja Transições");

        TestHttpClient.Response created = api.post(
                "/v1/payments",
                paymentBody(3_501, "tok_transition_1"),
                idempotentHeaders(merchant.apiKey(), "transition-1"));

        assertThat(created.status()).as(created.body()).isEqualTo(201);
        assertThat(created.json().get("status").asText()).isEqualTo("AUTHORIZED");
        assertThat(created.json().get("psp_reference").asText())
                .isEqualTo(DEFAULT_PSP_REFERENCE);

        String paymentId = created.json().get("id").asText();
        List<Map<String, Object>> history = jdbcTemplate.queryForList(
                "select from_status, to_status, reason from payment_status_history "
                        + "where payment_id = ? order by id",
                UUID.fromString(paymentId));

        assertThat(history).hasSize(2);
        assertThat(history.get(0))
                .containsEntry("from_status", null)
                .containsEntry("to_status", "PENDING")
                .containsEntry("reason", "payment_created");
        assertThat(history.get(1))
                .containsEntry("from_status", "PENDING")
                .containsEntry("to_status", "AUTHORIZED")
                .containsEntry("reason", "psp_authorized");
    }

    @Test
    void creationDeclinesAndFailsThroughThePsp() {
        CreatedMerchant merchant = createMerchant("Loja Recusas");

        PSP.stubFor(post(urlEqualTo("/psp/v1/authorizations"))
                .atPriority(1)
                .willReturn(json(201, authorizationBody("DECLINED", "insufficient_funds"))));

        TestHttpClient.Response declined = api.post(
                "/v1/payments",
                paymentBody(1_005, "tok_declined"),
                idempotentHeaders(merchant.apiKey(), "decline-1"));
        assertThat(declined.status()).as(declined.body()).isEqualTo(201);
        assertThat(declined.json().get("status").asText()).isEqualTo("DECLINED");
        assertThat(declined.json().get("decline_code").asText())
                .isEqualTo("insufficient_funds");
        PSP.verify(1, postRequestedFor(urlEqualTo("/psp/v1/authorizations")));

        PSP.stubFor(post(urlEqualTo("/psp/v1/authorizations"))
                .atPriority(1)
                .willReturn(aResponse().withStatus(422)));

        TestHttpClient.Response failed = api.post(
                "/v1/payments",
                paymentBody(1_000, "tok_rejected"),
                idempotentHeaders(merchant.apiKey(), "rejected-1"));
        assertThat(failed.status()).as(failed.body()).isEqualTo(201);
        assertThat(failed.json().get("status").asText()).isEqualTo("FAILED");
        assertThat(failed.json().get("last_psp_error").asText()).isEqualTo("psp_http_422");

        List<Map<String, Object>> attempts = jdbcTemplate.queryForList(
                "select operation, outcome, error_code, http_status from payment_attempt "
                        + "where payment_id = ? order by id",
                UUID.fromString(failed.json().get("id").asText()));
        assertThat(attempts).hasSize(1);
        assertThat(attempts.get(0))
                .containsEntry("operation", "AUTHORIZE")
                .containsEntry("outcome", "REJECTED")
                .containsEntry("error_code", "psp_http_422")
                .containsEntry("http_status", 422);
    }

    @Test
    void unknownResultStaysPendingAndReconcileResolves() {
        CreatedMerchant merchant = createMerchant("Loja Timeout");

        PSP.stubFor(post(urlEqualTo("/psp/v1/authorizations"))
                .atPriority(1)
                .willReturn(json(201, authorizationBody("AUTHORIZED", null))
                        .withFixedDelay(600)));

        TestHttpClient.Response created = api.post(
                "/v1/payments",
                paymentBody(1_051, "tok_timeout"),
                idempotentHeaders(merchant.apiKey(), "timeout-1"));

        assertThat(created.status()).as(created.body()).isEqualTo(201);
        assertThat(created.json().get("status").asText()).isEqualTo("PENDING");
        assertThat(created.json().get("psp_reference").isNull()).isTrue();
        assertThat(created.json().get("last_psp_error").asText()).isEqualTo("psp_timeout");

        String paymentId = created.json().get("id").asText();

        Integer pendingHistory = jdbcTemplate.queryForObject(
                "select count(*) from payment_status_history where payment_id = ? "
                        + "and from_status = to_status",
                Integer.class,
                UUID.fromString(paymentId));
        assertThat(pendingHistory).isZero();

        PSP.stubFor(get(urlPathMatching("/psp/v1/authorizations/by-reference/.*"))
                .atPriority(1)
                .willReturn(json(200, authorizationBody("AUTHORIZED", null))));

        TestHttpClient.Response reconciled = api.post(
                "/v1/admin/payments/" + paymentId + "/reconcile",
                "{}",
                adminHeaders());

        assertThat(reconciled.status()).as(reconciled.body()).isEqualTo(200);
        assertThat(reconciled.json().get("reconciled").asBoolean()).isTrue();
        assertThat(reconciled.json().get("psp_status").asText()).isEqualTo("AUTHORIZED");
        assertThat(reconciled.json().get("payment").get("status").asText())
                .isEqualTo("AUTHORIZED");
        assertThat(reconciled.json().get("payment").get("psp_reference").asText())
                .isEqualTo(DEFAULT_PSP_REFERENCE);

        TestHttpClient.Response again = api.post(
                "/v1/admin/payments/" + paymentId + "/reconcile",
                "{}",
                adminHeaders());
        assertThat(again.status()).isEqualTo(200);
        assertThat(again.json().get("reconciled").asBoolean()).isFalse();
        assertThat(again.json().get("reason").asText()).isEqualTo("already_resolved");

        PSP.verify(3, postRequestedFor(urlEqualTo("/psp/v1/authorizations")));
    }

    @Test
    void reconcileReportsMissingPspRecordWithoutReauthorizing() {
        CreatedMerchant merchant = createMerchant("Loja Timeout Lost");

        PSP.stubFor(post(urlEqualTo("/psp/v1/authorizations"))
                .atPriority(1)
                .willReturn(json(201, authorizationBody("AUTHORIZED", null))
                        .withFixedDelay(600)));

        TestHttpClient.Response created = api.post(
                "/v1/payments",
                paymentBody(1_000, "tok_timeout_lost"),
                idempotentHeaders(merchant.apiKey(), "lost-1"));
        String paymentId = created.json().get("id").asText();
        assertThat(created.json().get("status").asText()).isEqualTo("PENDING");

        TestHttpClient.Response reconciled = api.post(
                "/v1/admin/payments/" + paymentId + "/reconcile",
                "{}",
                adminHeaders());

        assertThat(reconciled.status()).as(reconciled.body()).isEqualTo(200);
        assertThat(reconciled.json().get("reconciled").asBoolean()).isFalse();
        assertThat(reconciled.json().get("reason").asText()).isEqualTo("psp_not_found");
        assertThat(reconciled.json().get("payment").get("status").asText())
                .isEqualTo("PENDING");

        PSP.verify(3, postRequestedFor(urlEqualTo("/psp/v1/authorizations")));
        PSP.verify(1, getRequestedFor(urlPathMatching(
                "/psp/v1/authorizations/by-reference/.*")));
    }

    @Test
    void intermittent500IsRetriedWithTheSamePspKey() {
        CreatedMerchant merchant = createMerchant("Loja Intermitente");

        PSP.stubFor(post(urlEqualTo("/psp/v1/authorizations"))
                .atPriority(1)
                .inScenario("intermittent")
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(aResponse().withStatus(500))
                .willSetStateTo("second"));
        PSP.stubFor(post(urlEqualTo("/psp/v1/authorizations"))
                .atPriority(1)
                .inScenario("intermittent")
                .whenScenarioStateIs("second")
                .willReturn(aResponse().withStatus(500))
                .willSetStateTo("third"));
        PSP.stubFor(post(urlEqualTo("/psp/v1/authorizations"))
                .atPriority(1)
                .inScenario("intermittent")
                .whenScenarioStateIs("third")
                .willReturn(json(201, authorizationBody("AUTHORIZED", null))));

        TestHttpClient.Response created = api.post(
                "/v1/payments",
                paymentBody(1_052, "tok_intermittent"),
                idempotentHeaders(merchant.apiKey(), "intermittent-1"));

        assertThat(created.status()).as(created.body()).isEqualTo(201);
        assertThat(created.json().get("status").asText()).isEqualTo("AUTHORIZED");

        List<Map<String, Object>> attempts = jdbcTemplate.queryForList(
                "select outcome, http_status from payment_attempt "
                        + "where payment_id = ? order by id",
                UUID.fromString(created.json().get("id").asText()));
        assertThat(attempts).hasSize(3);
        assertThat(attempts).extracting(row -> row.get("outcome"))
                .containsExactly("ERROR", "ERROR", "APPROVED");

        PSP.verify(3, postRequestedFor(urlEqualTo("/psp/v1/authorizations")));
    }

    @Test
    void temporaryTransitionsEndpointIsRemoved() {
        CreatedMerchant merchant = createMerchant("Loja Endpoint Removido");
        String paymentId = createPayment(merchant, "gone-1");

        TestHttpClient.Response removed = api.post(
                "/v1/admin/payments/" + paymentId + "/transitions",
                "{\"status\":\"AUTHORIZED\"}",
                adminHeaders());
        assertThat(removed.status()).isEqualTo(404);

        TestHttpClient.Response fetched = api.get(
                "/v1/payments/" + paymentId, merchantHeaders(merchant.apiKey()));
        assertThat(fetched.json().get("status").asText()).isEqualTo("AUTHORIZED");
    }

    @Test
    void reconcileRequiresAdminCredentials() {
        CreatedMerchant merchant = createMerchant("Loja Reconcile Auth");
        String paymentId = createPayment(merchant, "reconcile-auth");

        TestHttpClient.Response missing = api.post(
                "/v1/admin/payments/" + paymentId + "/reconcile",
                "{}",
                Map.of());
        assertThat(missing.status()).isEqualTo(401);

        TestHttpClient.Response merchantKey = api.post(
                "/v1/admin/payments/" + paymentId + "/reconcile",
                "{}",
                merchantHeaders(merchant.apiKey()));
        assertThat(merchantKey.status()).isEqualTo(401);
    }

    @Test
    void reconcileMissingPaymentReturns404() {
        TestHttpClient.Response missing = api.post(
                "/v1/admin/payments/" + UUID.randomUUID() + "/reconcile",
                "{}",
                adminHeaders());
        assertThat(missing.status()).isEqualTo(404);
        assertThat(missing.json().get("code").asText()).isEqualTo("payment_not_found");
    }

    private String createPayment(CreatedMerchant merchant, String key) {
        TestHttpClient.Response response = api.post(
                "/v1/payments",
                paymentBody(3_500, "tok_" + key.replace('-', '_')),
                idempotentHeaders(merchant.apiKey(), key));
        assertThat(response.status()).as(response.body()).isEqualTo(201);
        return response.json().get("id").asText();
    }
}
