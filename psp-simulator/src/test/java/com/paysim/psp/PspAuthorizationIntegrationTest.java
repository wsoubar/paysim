package com.paysim.psp;

import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import com.paysim.psp.application.PspSimulatorService;
import com.paysim.psp.support.PspTestClient;
import com.paysim.psp.support.PspTestClient.TestHttpException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "psp.timeout-delay-ms=250")
class PspAuthorizationIntegrationTest {

    private static final String TOKEN = "tok_sim_abc123";

    @LocalServerPort
    private int port;

    @Autowired
    private PspSimulatorService service;

    private PspTestClient psp;

    @BeforeEach
    void setUp() {
        service.reset();
        service.updateLatency(0);
        service.updateErrorRate(0);
        service.updateTimeoutDelay(250);
        service.updateIntermittentFailures(2);
        psp = new PspTestClient(port);
    }

    @Test
    void approvesByAmountSuffixAndExposesBothLookups() {
        String reference = reference();

        PspTestClient.Response created = authorize(1000, TOKEN, reference, "auth-1");

        assertThat(created.status()).as(created.body()).isEqualTo(201);
        assertThat(created.json().get("status").asText()).isEqualTo("AUTHORIZED");
        assertThat(created.json().get("psp_reference").asText()).startsWith("psp_");
        assertThat(created.json().get("reference").asText()).isEqualTo(reference);

        String pspReference = created.json().get("psp_reference").asText();
        PspTestClient.Response byPsp = psp.get("/psp/v1/authorizations/" + pspReference);
        PspTestClient.Response byReference =
                psp.get("/psp/v1/authorizations/by-reference/" + reference);

        assertThat(byPsp.status()).isEqualTo(200);
        assertThat(byReference.status()).isEqualTo(200);
        assertThat(byReference.json().get("psp_reference").asText()).isEqualTo(pspReference);
    }

    @Test
    void declinesWhenTheAmountSuffixIsFive() {
        PspTestClient.Response response = authorize(1005, TOKEN, reference(), "auth-decline");

        assertThat(response.status()).isEqualTo(201);
        assertThat(response.json().get("status").asText()).isEqualTo("DECLINED");
        assertThat(response.json().get("decline_code").asText()).isEqualTo("insufficient_funds");
    }

    @Test
    void tokenScenarioWinsOverAmountScenario() {
        PspTestClient.Response response =
                authorize(1000, "tok_declined_0002", reference(), "auth-token-wins");

        assertThat(response.status()).isEqualTo(201);
        assertThat(response.json().get("status").asText()).isEqualTo("DECLINED");
    }

    @Test
    void timeoutRegistersTheAuthorizationBeforeDelayingTheResponse() {
        String reference = reference();

        assertThatThrownBy(() -> psp.post(
                "/psp/v1/authorizations",
                authBody(1051, TOKEN, reference),
                Map.of("Idempotency-Key", "auth-timeout"),
                Duration.ofMillis(100)))
                .isInstanceOf(TestHttpException.class)
                .hasCauseInstanceOf(HttpTimeoutException.class);

        PspTestClient.Response resolved =
                psp.get("/psp/v1/authorizations/by-reference/" + reference);

        assertThat(resolved.status()).isEqualTo(200);
        assertThat(resolved.json().get("status").asText()).isEqualTo("AUTHORIZED");
    }

    @Test
    void timeoutLostDoesNotRegisterTheAuthorization() {
        String reference = reference();

        assertThatThrownBy(() -> psp.post(
                "/psp/v1/authorizations",
                authBody(1000, "tok_timeout_lost", reference),
                Map.of("Idempotency-Key", "auth-timeout-lost"),
                Duration.ofMillis(100)))
                .isInstanceOf(TestHttpException.class)
                .hasCauseInstanceOf(HttpTimeoutException.class);

        PspTestClient.Response resolved =
                psp.get("/psp/v1/authorizations/by-reference/" + reference);

        assertThat(resolved.status()).isEqualTo(404);
        assertThat(resolved.json().get("code").asText()).isEqualTo("authorization_not_found");
    }

    @Test
    void intermittent500FailsTwiceThenApprovesWithTheSameIdempotencyKey() {
        String reference = reference();

        PspTestClient.Response first = authorize(1052, TOKEN, reference, "auth-500");
        PspTestClient.Response second = authorize(1052, TOKEN, reference, "auth-500");
        PspTestClient.Response third = authorize(1052, TOKEN, reference, "auth-500");
        PspTestClient.Response replay = authorize(1052, TOKEN, reference, "auth-500");

        assertThat(first.status()).isEqualTo(500);
        assertThat(second.status()).isEqualTo(500);
        assertThat(third.status()).isEqualTo(201);
        assertThat(third.json().get("status").asText()).isEqualTo("AUTHORIZED");
        assertThat(replay.status()).isEqualTo(201);
        assertThat(replay.json().get("psp_reference").asText())
                .isEqualTo(third.json().get("psp_reference").asText());

        List<Map<String, Object>> authorizationRequests = service.requests(reference, 100)
                .stream()
                .filter(request -> "AUTHORIZE".equals(request.operation()))
                .map(request -> Map.<String, Object>of(
                        "status", request.status(),
                        "key", request.idempotencyKey()))
                .toList();
        assertThat(authorizationRequests).hasSize(4);
        assertThat(authorizationRequests).extracting(entry -> entry.get("key"))
                .containsOnly("auth-500");
    }

    @Test
    void error500TokenAlwaysFails() {
        PspTestClient.Response response =
                authorize(1000, "tok_error_500", reference(), "auth-error-token");

        assertThat(response.status()).isEqualTo(500);
        assertThat(response.json().get("code").asText()).isEqualTo("psp_internal_error");
    }

    @Test
    void sameIdempotencyKeyReplaysAndDifferentBodyConflicts() {
        String reference = reference();

        PspTestClient.Response first = authorize(1000, TOKEN, reference, "auth-idem");
        PspTestClient.Response replay = authorize(1000, TOKEN, reference, "auth-idem");
        PspTestClient.Response conflict = authorize(2000, TOKEN, reference, "auth-idem");

        assertThat(first.status()).isEqualTo(201);
        assertThat(replay.status()).isEqualTo(201);
        assertThat(replay.json().get("psp_reference").asText())
                .isEqualTo(first.json().get("psp_reference").asText());
        assertThat(conflict.status()).isEqualTo(409);
        assertThat(conflict.json().get("code").asText()).isEqualTo("idempotency_conflict");
    }

    @Test
    void captureAndCancellationAreIdempotentAndEnforceState() {
        PspTestClient.Response created = authorize(1000, TOKEN, reference(), "auth-capture");
        String pspReference = created.json().get("psp_reference").asText();

        PspTestClient.Response captured = psp.post(
                "/psp/v1/authorizations/" + pspReference + "/captures",
                "{}",
                "capture-1");
        PspTestClient.Response capturedReplay = psp.post(
                "/psp/v1/authorizations/" + pspReference + "/captures",
                "{}",
                "capture-1");
        PspTestClient.Response secondCapture = psp.post(
                "/psp/v1/authorizations/" + pspReference + "/captures",
                "{}",
                "capture-2");
        PspTestClient.Response canceledAfterCapture = psp.post(
                "/psp/v1/authorizations/" + pspReference + "/cancellations",
                "{}",
                "cancel-1");

        assertThat(captured.status()).isEqualTo(200);
        assertThat(captured.json().get("status").asText()).isEqualTo("CAPTURED");
        assertThat(capturedReplay.json().get("status").asText()).isEqualTo("CAPTURED");
        assertThat(secondCapture.status()).isEqualTo(409);
        assertThat(secondCapture.json().get("code").asText())
                .isEqualTo("invalid_authorization_state");
        assertThat(canceledAfterCapture.status()).isEqualTo(409);

        String other = authorize(1000, TOKEN, reference(), "auth-cancel")
                .json().get("psp_reference").asText();
        PspTestClient.Response canceled = psp.post(
                "/psp/v1/authorizations/" + other + "/cancellations",
                "{}",
                "cancel-other");
        PspTestClient.Response canceledReplay = psp.post(
                "/psp/v1/authorizations/" + other + "/cancellations",
                "{}",
                "cancel-other");
        PspTestClient.Response captureAfterCancel = psp.post(
                "/psp/v1/authorizations/" + other + "/captures",
                "{}",
                "capture-other");

        assertThat(canceled.status()).isEqualTo(200);
        assertThat(canceled.json().get("status").asText()).isEqualTo("CANCELED");
        assertThat(canceledReplay.json().get("status").asText()).isEqualTo("CANCELED");
        assertThat(captureAfterCancel.status()).isEqualTo(409);
    }

    @Test
    void failureRateOneMakesAuthorizationFail() {
        service.updateErrorRate(1.0);

        PspTestClient.Response response = authorize(1000, TOKEN, reference(), "auth-rate");

        assertThat(response.status()).isEqualTo(500);
    }

    @Test
    void reservedPhase3AmountIsApprovedInPhase2() {
        PspTestClient.Response response = authorize(1077, TOKEN, reference(), "auth-77");

        assertThat(response.status()).isEqualTo(201);
        assertThat(response.json().get("status").asText()).isEqualTo("AUTHORIZED");
    }

    @Test
    void resetClearsAuthorizationsAndRequests() {
        String reference = reference();
        authorize(1000, TOKEN, reference, "auth-reset");

        psp.post("/sim/admin/reset", null, Map.of());

        assertThat(psp.get("/psp/v1/authorizations/by-reference/" + reference).status())
                .isEqualTo(404);

        psp.post("/sim/admin/reset", null, Map.of());
        assertThat(psp.get("/sim/admin/requests").json()).isEmpty();
    }

    @Test
    void requiresAValidIdempotencyKey() {
        PspTestClient.Response missing = psp.post(
                "/psp/v1/authorizations",
                authBody(1000, TOKEN, reference()),
                Map.of());
        PspTestClient.Response invalid = psp.post(
                "/psp/v1/authorizations",
                authBody(1000, TOKEN, reference()),
                Map.of("Idempotency-Key", "space key"));

        assertThat(missing.status()).isEqualTo(400);
        assertThat(missing.json().get("code").asText()).isEqualTo("missing_idempotency_key");
        assertThat(invalid.status()).isEqualTo(400);
        assertThat(invalid.json().get("code").asText()).isEqualTo("invalid_idempotency_key");
    }

    @Test
    void unknownAuthorizationReturns404() {
        PspTestClient.Response response =
                psp.get("/psp/v1/authorizations/psp_missing");

        assertThat(response.status()).isEqualTo(404);
        assertThat(response.json().get("code").asText()).isEqualTo("authorization_not_found");
    }

    private PspTestClient.Response authorize(
            long amountCents, String token, String reference, String key) {
        return psp.post(
                "/psp/v1/authorizations",
                authBody(amountCents, token, reference),
                key);
    }

    private static String authBody(long amountCents, String token, String reference) {
        return """
                {
                  "amount_cents": %d,
                  "currency": "BRL",
                  "payment_token": "%s",
                  "reference": "%s",
                  "description": "Pedido de teste"
                }
                """.formatted(amountCents, token, reference);
    }

    private static String reference() {
        return "payment-" + UUID.randomUUID();
    }
}
