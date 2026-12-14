package com.paysim.payments.infrastructure.psp;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.paysim.payments.application.psp.PspGateway.Outcome;
import com.paysim.payments.application.psp.PspGateway.PspAuthorizationCommand;
import com.paysim.payments.application.psp.PspGateway.PspCallResult;
import com.paysim.payments.application.psp.PspGateway.PspLookupResult;
import com.paysim.payments.application.psp.PspGateway.PspStatus;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.assertj.core.api.Assertions.assertThat;

class PspHttpGatewayTest {

    private static final String AUTHORIZE_PATH = "/psp/v1/authorizations";

    private WireMockServer psp;
    private SimpleMeterRegistry meterRegistry;

    @BeforeEach
    void setUp() {
        psp = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        psp.start();
        meterRegistry = new SimpleMeterRegistry();
    }

    @AfterEach
    void tearDown() {
        psp.stop();
        meterRegistry.close();
    }

    @Test
    void resolvesAnApprovedAuthorization() {
        psp.stubFor(post(urlEqualTo(AUTHORIZE_PATH))
                .willReturn(json(201, authorizedBody())));
        PspAuthorizationCommand command = command();

        PspCallResult result = gateway(Duration.ofSeconds(2), 3).gateway().authorize(command);

        assertThat(result.outcome()).isEqualTo(Outcome.RESOLVED);
        assertThat(result.status()).isEqualTo(PspStatus.AUTHORIZED);
        assertThat(result.pspReference()).isEqualTo("psp_1");
        assertThat(result.attempts()).hasSize(1);
        psp.verify(1, postRequestedFor(urlEqualTo(AUTHORIZE_PATH))
                .withHeader("Idempotency-Key", equalTo("auth-" + command.paymentId())));
    }

    @Test
    void retries500WithTheSameIdempotencyKeyAndThenApproves() {
        psp.stubFor(post(urlEqualTo(AUTHORIZE_PATH))
                .inScenario("intermittent")
                .whenScenarioStateIs(STARTED)
                .willReturn(aResponse().withStatus(500))
                .willSetStateTo("second"));
        psp.stubFor(post(urlEqualTo(AUTHORIZE_PATH))
                .inScenario("intermittent")
                .whenScenarioStateIs("second")
                .willReturn(aResponse().withStatus(500))
                .willSetStateTo("third"));
        psp.stubFor(post(urlEqualTo(AUTHORIZE_PATH))
                .inScenario("intermittent")
                .whenScenarioStateIs("third")
                .willReturn(json(201, authorizedBody())));
        PspAuthorizationCommand command = command();

        PspCallResult result = gateway(Duration.ofSeconds(2), 3).gateway().authorize(command);

        assertThat(result.outcome()).isEqualTo(Outcome.RESOLVED);
        assertThat(result.attempts()).hasSize(3);
        assertThat(result.attempts()).extracting(attempt -> attempt.outcome())
                .containsExactly("ERROR", "ERROR", "APPROVED");
        psp.verify(3, postRequestedFor(urlEqualTo(AUTHORIZE_PATH))
                .withHeader("Idempotency-Key", equalTo("auth-" + command.paymentId())));
    }

    @Test
    void treatsExhausted500AsUnknown() {
        psp.stubFor(post(urlEqualTo(AUTHORIZE_PATH))
                .willReturn(aResponse().withStatus(503)));

        PspCallResult result = gateway(Duration.ofSeconds(2), 3).gateway().authorize(command());

        assertThat(result.outcome()).isEqualTo(Outcome.UNKNOWN);
        assertThat(result.errorCode()).isEqualTo("psp_server_error");
        assertThat(result.attempts()).hasSize(3);
        psp.verify(3, postRequestedFor(urlEqualTo(AUTHORIZE_PATH)));
    }

    @Test
    void treatsReadTimeoutAsUnknown() {
        psp.stubFor(post(urlEqualTo(AUTHORIZE_PATH))
                .willReturn(json(201, authorizedBody()).withFixedDelay(400)));

        PspCallResult result = gateway(Duration.ofMillis(100), 1).gateway().authorize(command());

        assertThat(result.outcome()).isEqualTo(Outcome.UNKNOWN);
        assertThat(result.errorCode()).isEqualTo("psp_timeout");
        assertThat(result.attempts()).hasSize(1);
    }

    @Test
    void treatsConnectionRefusedAsUnavailable() {
        PspCallResult result = gateway(
                "http://127.0.0.1:1", Duration.ofMillis(100), 1).gateway().authorize(command());

        assertThat(result.outcome()).isEqualTo(Outcome.UNAVAILABLE);
        assertThat(result.errorCode()).isEqualTo("psp_unavailable");
        assertThat(result.attempts()).hasSize(1);
    }

    @Test
    void lookupFindsTheAuthorizationByReference() {
        UUID paymentId = UUID.fromString("00000000-0000-0000-0000-000000000001");
        psp.stubFor(get(urlEqualTo(
                        "/psp/v1/authorizations/by-reference/" + paymentId))
                .willReturn(json(200, authorizedBody())));

        PspLookupResult result = gateway(Duration.ofSeconds(2), 3)
                .gateway()
                .findByReference(paymentId);

        assertThat(result.authorization()).isPresent();
        assertThat(result.authorization().orElseThrow().status())
                .isEqualTo(PspStatus.AUTHORIZED);
        assertThat(result.authorization().orElseThrow().pspReference())
                .isEqualTo("psp_1");
    }

    @Test
    void lookupReportsMissingAuthorizationWithoutRetrying() {
        UUID paymentId = UUID.fromString("00000000-0000-0000-0000-000000000002");
        psp.stubFor(get(urlEqualTo(
                        "/psp/v1/authorizations/by-reference/" + paymentId))
                .willReturn(aResponse().withStatus(404)));

        PspLookupResult result = gateway(Duration.ofSeconds(2), 3)
                .gateway()
                .findByReference(paymentId);

        assertThat(result.authorization()).isEmpty();
        assertThat(result.errorCode()).isEqualTo("not_found");
        psp.verify(1, getRequestedFor(urlEqualTo(
                "/psp/v1/authorizations/by-reference/" + paymentId)));
    }

    @Test
    void lookupIsUnavailableWhenThePspFailsAfterRetries() {
        UUID paymentId = UUID.fromString("00000000-0000-0000-0000-000000000003");
        psp.stubFor(get(urlEqualTo(
                        "/psp/v1/authorizations/by-reference/" + paymentId))
                .willReturn(aResponse().withStatus(500)));

        PspLookupResult result = gateway(Duration.ofSeconds(2), 2)
                .gateway()
                .findByReference(paymentId);

        assertThat(result.authorization()).isEmpty();
        assertThat(result.errorCode()).isEqualTo("psp_server_error");
        assertThat(result.attempts()).hasSize(2);
    }

    @Test
    void doesNotRetryDeclines() {
        psp.stubFor(post(urlEqualTo(AUTHORIZE_PATH))
                .willReturn(json(201, """
                        {"psp_reference":"psp_declined","status":"DECLINED",
                         "amount_cents":1000,"currency":"BRL",
                         "reference":"payment-1","decline_code":"insufficient_funds"}
                        """)));

        PspCallResult result = gateway(Duration.ofSeconds(2), 3).gateway().authorize(command());

        assertThat(result.outcome()).isEqualTo(Outcome.RESOLVED);
        assertThat(result.status()).isEqualTo(PspStatus.DECLINED);
        assertThat(result.declineCode()).isEqualTo("insufficient_funds");
        psp.verify(1, postRequestedFor(urlEqualTo(AUTHORIZE_PATH)));
    }

    @Test
    void doesNotRetryClientErrors() {
        psp.stubFor(post(urlEqualTo(AUTHORIZE_PATH))
                .willReturn(aResponse().withStatus(422)));

        PspCallResult result = gateway(Duration.ofSeconds(2), 3).gateway().authorize(command());

        assertThat(result.outcome()).isEqualTo(Outcome.REJECTED);
        assertThat(result.errorCode()).isEqualTo("psp_http_422");
        psp.verify(1, postRequestedFor(urlEqualTo(AUTHORIZE_PATH)));
    }

    @Test
    void treatsInvalidJsonAsUnknown() {
        psp.stubFor(post(urlEqualTo(AUTHORIZE_PATH))
                .willReturn(aResponse()
                        .withStatus(201)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"psp_reference\":\"psp_1\",\"status\":\"BOGUS\"}")));

        PspCallResult result = gateway(Duration.ofSeconds(2), 3).gateway().authorize(command());

        assertThat(result.outcome()).isEqualTo(Outcome.UNKNOWN);
        assertThat(result.errorCode()).isEqualTo("invalid_psp_response");
        psp.verify(1, postRequestedFor(urlEqualTo(AUTHORIZE_PATH)));
    }

    @Test
    void opensTheCircuitBreakerAndFailsFastWithoutCallingThePsp() {
        psp.stubFor(post(urlEqualTo(AUTHORIZE_PATH))
                .willReturn(aResponse().withStatus(500)));
        Fixture fixture = gateway(
                Duration.ofSeconds(2), 1, 2, 2, 50.0f, Duration.ofMillis(150), 1);
        CircuitBreaker breaker = fixture.breaker();

        PspCallResult first = fixture.gateway().authorize(command());
        PspCallResult second = fixture.gateway().authorize(command());
        PspCallResult open = fixture.gateway().authorize(command());

        assertThat(first.outcome()).isEqualTo(Outcome.UNKNOWN);
        assertThat(second.outcome()).isEqualTo(Outcome.UNKNOWN);
        assertThat(open.outcome()).isEqualTo(Outcome.UNAVAILABLE);
        assertThat(open.errorCode()).isEqualTo("circuit_open");
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
        psp.verify(2, postRequestedFor(urlEqualTo(AUTHORIZE_PATH)));
    }

    @Test
    void circuitOpeningMidRetryAfterServerErrorsIsUnknownNotUnavailable() {
        // minCalls=2: a segunda tentativa com 500 abre o CB; a terceira é
        // bloqueada sem tocar no PSP. Como as anteriores podem ter sido
        // processadas, o resultado é UNKNOWN (conciliável), não UNAVAILABLE.
        psp.stubFor(post(urlEqualTo(AUTHORIZE_PATH))
                .willReturn(aResponse().withStatus(500)));
        Fixture fixture = gateway(
                Duration.ofSeconds(2), 3, 10, 2, 50.0f, Duration.ofSeconds(5), 1);

        PspCallResult result = fixture.gateway().authorize(command());

        assertThat(result.outcome()).isEqualTo(Outcome.UNKNOWN);
        assertThat(result.errorCode()).isEqualTo("circuit_open");
        assertThat(result.attempts()).extracting(attempt -> attempt.outcome())
                .containsExactly("ERROR", "ERROR", "CIRCUIT_OPEN");
        assertThat(fixture.breaker().getState()).isEqualTo(CircuitBreaker.State.OPEN);
        psp.verify(2, postRequestedFor(urlEqualTo(AUTHORIZE_PATH)));
    }

    @Test
    void halfOpenAndClosesAfterASuccessfulProbe() throws Exception {
        psp.stubFor(post(urlEqualTo(AUTHORIZE_PATH))
                .willReturn(aResponse().withStatus(500)));
        Fixture fixture = gateway(
                Duration.ofSeconds(2), 1, 2, 2, 50.0f, Duration.ofMillis(150), 1);
        CircuitBreaker breaker = fixture.breaker();

        fixture.gateway().authorize(command());
        fixture.gateway().authorize(command());
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);

        List<CircuitBreaker.State> transitions = new java.util.concurrent.CopyOnWriteArrayList<>();
        breaker.getEventPublisher().onStateTransition(event ->
                transitions.add(event.getStateTransition().getToState()));

        Thread.sleep(250);
        psp.stubFor(post(urlEqualTo(AUTHORIZE_PATH))
                .willReturn(json(201, authorizedBody())));

        PspCallResult probe = fixture.gateway().authorize(command());

        assertThat(probe.outcome()).isEqualTo(Outcome.RESOLVED);
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(transitions).contains(CircuitBreaker.State.HALF_OPEN);
        assertThat(transitions).contains(CircuitBreaker.State.CLOSED);
    }

    @Test
    void exposesMetricsForCalls() {
        psp.stubFor(post(urlEqualTo(AUTHORIZE_PATH))
                .willReturn(json(201, authorizedBody())));

        gateway(Duration.ofSeconds(2), 3).gateway().authorize(command());

        assertThat(meterRegistry.get("paysim.psp.calls")
                .tag("operation", "authorize")
                .tag("outcome", "resolved")
                .counter()
                .count()).isEqualTo(1.0);
        assertThat(meterRegistry.get("paysim.psp.call.duration")
                .tag("operation", "authorize")
                .timer()
                .count()).isEqualTo(1);
    }

    private Fixture gateway(Duration readTimeout, int maxAttempts) {
        return gateway(psp.baseUrl(), readTimeout, maxAttempts);
    }

    private Fixture gateway(String baseUrl, Duration readTimeout, int maxAttempts) {
        return gateway(baseUrl, readTimeout, maxAttempts, 10, 5, 50.0f,
                Duration.ofSeconds(5), 2);
    }

    private Fixture gateway(
            Duration readTimeout,
            int maxAttempts,
            int windowSize,
            int minimumCalls,
            float failureRate,
            Duration openState,
            int halfOpenCalls) {
        return gateway(psp.baseUrl(), readTimeout, maxAttempts, windowSize,
                minimumCalls, failureRate, openState, halfOpenCalls);
    }

    private Fixture gateway(
            String baseUrl,
            Duration readTimeout,
            int maxAttempts,
            int windowSize,
            int minimumCalls,
            float failureRate,
            Duration openState,
            int halfOpenCalls) {
        PspProperties properties = new PspProperties(
                baseUrl,
                Duration.ofMillis(200),
                readTimeout,
                Duration.ofSeconds(1),
                new PspProperties.Retry(
                        maxAttempts, Duration.ofMillis(10), Duration.ofMillis(20), 0.0),
                new PspProperties.CircuitBreaker(
                        windowSize, minimumCalls, failureRate, openState, halfOpenCalls));
        PspClientConfiguration configuration = new PspClientConfiguration();
        PspApiClient client = new PspApiClient(configuration.pspRestClient(properties));
        var circuitBreakerRegistry = configuration.pspCircuitBreakerRegistry(properties);
        PspHttpGateway gateway = new PspHttpGateway(
                client,
                circuitBreakerRegistry,
                configuration.pspRetryRegistry(properties),
                meterRegistry,
                Clock.systemUTC());
        return new Fixture(
                gateway,
                circuitBreakerRegistry.circuitBreaker(PspClientConfiguration.INSTANCE_NAME));
    }

    private record Fixture(PspHttpGateway gateway, CircuitBreaker breaker) {
    }

    private static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder json(
            int status, String body) {
        return aResponse()
                .withStatus(status)
                .withHeader("Content-Type", "application/json")
                .withBody(body);
    }

    private static String authorizedBody() {
        return """
                {"psp_reference":"psp_1","status":"AUTHORIZED",
                 "amount_cents":1000,"currency":"BRL","reference":"payment-1"}
                """;
    }

    private static PspAuthorizationCommand command() {
        return new PspAuthorizationCommand(
                UUID.randomUUID(), 1000, "BRL", "tok_sim_abc", "Pedido de teste");
    }
}
