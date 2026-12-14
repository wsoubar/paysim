package com.paysim.payments.infrastructure.psp;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryRegistry;
import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.stereotype.Component;

import com.paysim.payments.application.psp.PspGateway;

/**
 * Adaptador resiliente do {@link PspGateway}.
 *
 * <p>O retry envolve o circuit breaker: cada tentativa é contabilizada e o
 * circuit breaker pode negar a chamada sem tocar no PSP. Timeouts, 5xx e
 * respostas inválidas são resultados desconhecidos; connection refused e
 * connect timeout são indisponibilidade comprovada. Se qualquer tentativa já
 * pôde ter chegado ao PSP, o resultado é desconhecido mesmo que uma tentativa
 * posterior seja bloqueada pelo circuit breaker ou recuse a conexão: não é
 * possível provar que nada foi processado.</p>
 */
@Component
public class PspHttpGateway implements PspGateway {

    private final PspApiClient client;
    private final CircuitBreaker circuitBreaker;
    private final Retry retry;
    private final MeterRegistry meterRegistry;
    private final Clock clock;

    public PspHttpGateway(
            PspApiClient client,
            CircuitBreakerRegistry circuitBreakerRegistry,
            RetryRegistry retryRegistry,
            MeterRegistry meterRegistry,
            Clock clock) {
        this.client = client;
        this.circuitBreaker = circuitBreakerRegistry.circuitBreaker(
                PspClientConfiguration.INSTANCE_NAME);
        this.retry = retryRegistry.retry(PspClientConfiguration.INSTANCE_NAME);
        this.meterRegistry = meterRegistry;
        this.clock = clock;
    }

    @Override
    public PspCallResult authorize(PspAuthorizationCommand command) {
        return execute("authorize", () -> client.authorize(command));
    }

    @Override
    public PspCallResult capture(PspCaptureCommand command) {
        return execute("capture", () -> client.capture(command));
    }

    @Override
    public PspCallResult cancel(PspCancelCommand command) {
        return execute("cancel", () -> client.cancel(command));
    }

    @Override
    public PspLookupResult findByReference(UUID paymentId) {
        Instant started = clock.instant();
        List<PspAttempt> attempts = new ArrayList<>();
        AtomicInteger sequence = new AtomicInteger();

        Supplier<Optional<PspApiResponse>> recorded = () -> {
            int attemptNumber = sequence.incrementAndGet();
            Instant attemptStarted = clock.instant();
            try {
                Optional<PspApiResponse> response = client.findByReference(paymentId);
                if (response.isEmpty()) {
                    attempts.add(attempt(
                            attemptNumber, "NOT_FOUND", null, "not_found",
                            "PSP has no authorization for the reference", 404,
                            attemptStarted));
                } else {
                    PspApiResponse body = response.get();
                    PspStatus status = parseStatus(body.status());
                    attempts.add(attempt(
                            attemptNumber, attemptOutcome(status), body.pspReference(),
                            null, null, 200, attemptStarted));
                }
                return response;
            } catch (PspServerException ex) {
                attempts.add(attempt(
                        attemptNumber, "ERROR", null, "psp_server_error",
                        ex.getMessage(), ex.status(), attemptStarted));
                throw ex;
            } catch (PspTransportException ex) {
                attempts.add(attempt(
                        attemptNumber, "TIMEOUT", null, ex.code(),
                        ex.getMessage(), null, attemptStarted));
                throw ex;
            } catch (PspProtocolException ex) {
                attempts.add(attempt(
                        attemptNumber, "PROTOCOL_ERROR", null, "invalid_psp_response",
                        ex.getMessage(), null, attemptStarted));
                throw ex;
            }
        };

        PspLookupResult result;
        try {
            Optional<PspApiResponse> response = Retry.decorateSupplier(
                            retry, () -> circuitBreaker.executeSupplier(recorded))
                    .get();
            if (response.isEmpty()) {
                result = PspLookupResult.missing(attempts);
            } else {
                PspApiResponse body = response.get();
                PspStatus status = parseStatus(body.status());
                result = PspLookupResult.found(
                        new PspAuthorizationSnapshot(
                                body.pspReference(), status, body.declineCode()),
                        attempts);
            }
        } catch (CallNotPermittedException ex) {
            attempts.add(attempt(
                    sequence.incrementAndGet(), "CIRCUIT_OPEN", null, "circuit_open",
                    ex.getMessage(), null, clock.instant()));
            result = PspLookupResult.unavailable("circuit_open", attempts);
        } catch (PspTransportException ex) {
            result = PspLookupResult.unavailable(ex.code(), attempts);
        } catch (PspServerException ex) {
            result = PspLookupResult.unavailable("psp_server_error", attempts);
        } catch (PspProtocolException ex) {
            result = PspLookupResult.unavailable("invalid_psp_response", attempts);
        } catch (PspClientException ex) {
            result = PspLookupResult.unavailable(ex.code(), attempts);
        }

        recordMetrics("lookup", result.authorization().isPresent()
                ? "found"
                : (result.errorCode() == null ? "not_found" : result.errorCode()),
                started);
        return result;
    }

    private PspCallResult execute(String operation, Supplier<PspApiResponse> call) {
        Instant started = clock.instant();
        List<PspAttempt> attempts = new ArrayList<>();
        AtomicInteger sequence = new AtomicInteger();

        Supplier<PspApiResponse> recorded = () -> {
            int attemptNumber = sequence.incrementAndGet();
            Instant attemptStarted = clock.instant();
            try {
                PspApiResponse response = call.get();
                PspStatus status = parseStatus(response.status());
                attempts.add(attempt(
                        attemptNumber, attemptOutcome(status), response.pspReference(),
                        null, null, 201, attemptStarted));
                return response;
            } catch (PspTransportException ex) {
                attempts.add(attempt(
                        attemptNumber,
                        ex.definitelyNotSent() ? "UNAVAILABLE" : "TIMEOUT",
                        null,
                        ex.code(),
                        ex.getMessage(),
                        null,
                        attemptStarted));
                throw ex;
            } catch (PspServerException ex) {
                attempts.add(attempt(
                        attemptNumber, "ERROR", null, "psp_server_error",
                        ex.getMessage(), ex.status(), attemptStarted));
                throw ex;
            } catch (PspClientException ex) {
                attempts.add(attempt(
                        attemptNumber, "REJECTED", null, ex.code(),
                        ex.getMessage(), ex.status(), attemptStarted));
                throw ex;
            } catch (PspProtocolException ex) {
                attempts.add(attempt(
                        attemptNumber, "PROTOCOL_ERROR", null, "invalid_psp_response",
                        ex.getMessage(), null, attemptStarted));
                throw ex;
            }
        };

        PspCallResult result;
        try {
            PspApiResponse response = Retry.decorateSupplier(
                            retry, () -> circuitBreaker.executeSupplier(recorded))
                    .get();
            PspStatus status = parseStatus(response.status());
            result = PspCallResult.resolved(
                    status, response.pspReference(), response.declineCode(), attempts);
        } catch (CallNotPermittedException ex) {
            attempts.add(attempt(
                    sequence.incrementAndGet(), "CIRCUIT_OPEN", null, "circuit_open",
                    ex.getMessage(), null, clock.instant()));
            result = mayHaveBeenProcessed(attempts)
                    ? PspCallResult.unknown(
                            "circuit_open",
                            "Circuit breaker opened after indeterminate PSP attempts",
                            attempts)
                    : PspCallResult.unavailable(
                            "circuit_open", "Circuit breaker is open for the PSP", attempts);
        } catch (PspClientException ex) {
            result = PspCallResult.rejected(ex.code(), ex.getMessage(), attempts);
        } catch (PspTransportException ex) {
            result = mayHaveBeenProcessed(attempts) || !ex.definitelyNotSent()
                    ? PspCallResult.unknown(ex.code(), ex.getMessage(), attempts)
                    : PspCallResult.unavailable(ex.code(), ex.getMessage(), attempts);
        } catch (PspServerException ex) {
            result = PspCallResult.unknown(
                    "psp_server_error", ex.getMessage(), attempts);
        } catch (PspProtocolException ex) {
            result = PspCallResult.unknown(
                    "invalid_psp_response", ex.getMessage(), attempts);
        } catch (RuntimeException ex) {
            result = PspCallResult.unknown(
                    "psp_unexpected_error", ex.getMessage(), attempts);
        }

        recordMetrics(operation, result.outcome().name().toLowerCase(Locale.ROOT), started);
        return result;
    }

    /**
     * Indica se alguma tentativa pode ter sido processada pelo PSP (timeout de
     * leitura, 5xx ou resposta inválida). Depois disso, nenhuma tentativa
     * posterior -- bloqueada ou com conexão recusada -- prova o contrário.
     */
    private static boolean mayHaveBeenProcessed(List<PspAttempt> attempts) {
        return attempts.stream().anyMatch(attempt ->
                "TIMEOUT".equals(attempt.outcome())
                        || "ERROR".equals(attempt.outcome())
                        || "PROTOCOL_ERROR".equals(attempt.outcome()));
    }

    private PspAttempt attempt(
            int number,
            String outcome,
            String pspReference,
            String errorCode,
            String detail,
            Integer httpStatus,
            Instant startedAt) {
        return new PspAttempt(
                number, outcome, pspReference, errorCode, detail,
                httpStatus, startedAt, clock.instant());
    }

    private void recordMetrics(String operation, String outcome, Instant started) {
        meterRegistry.counter(
                        "paysim.psp.calls",
                        "operation", operation,
                        "outcome", outcome)
                .increment();
        meterRegistry.timer("paysim.psp.call.duration", "operation", operation)
                .record(Duration.between(started, clock.instant()));
    }

    private static PspStatus parseStatus(String value) {
        return PspStatus.from(value)
                .orElseThrow(() -> new PspProtocolException(
                        "Unknown PSP status: " + value));
    }

    private static String attemptOutcome(PspStatus status) {
        return switch (status) {
            case AUTHORIZED -> "APPROVED";
            case DECLINED -> "DECLINED";
            case CAPTURED -> "CAPTURED";
            case CANCELED -> "CANCELED";
        };
    }
}
