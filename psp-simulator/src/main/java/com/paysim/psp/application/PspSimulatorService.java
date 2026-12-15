package com.paysim.psp.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.stereotype.Service;

import com.paysim.psp.api.AuthorizationRequest;
import com.paysim.psp.api.AuthorizationResponse;
import com.paysim.psp.api.CancellationRequest;
import com.paysim.psp.api.CaptureRequest;
import com.paysim.psp.api.PspRequestLog;
import com.paysim.psp.api.SimulatorConfigResponse;
import com.paysim.psp.domain.PspAuthorization;
import com.paysim.psp.domain.PspStatus;
import com.paysim.psp.domain.Scenario;
import com.paysim.psp.domain.ScenarioResolver;

/**
 * Estado em memória e regras do PSP simulado.
 *
 * <p>Reiniciar o processo apaga autorizações, chaves de idempotência,
 * contadores e requisições registradas. O lock único serializa as mutações de
 * estado; o atraso dos cenários de timeout acontece fora do lock.</p>
 */
@Service
public class PspSimulatorService {

    private static final Pattern IDEMPOTENCY_KEY =
            Pattern.compile("[A-Za-z0-9._:-]{1,255}");

    private final SimulatorSettings settings;
    private final ReentrantLock lock = new ReentrantLock();
    private final Map<String, PspAuthorization> byPspReference = new HashMap<>();
    private final Map<String, PspAuthorization> byReference = new HashMap<>();
    private final Map<IdempotencyScope, StoredResponse> idempotency = new HashMap<>();
    private final Map<String, Integer> intermittentCounters = new HashMap<>();
    private final List<PspRequestLog> requests = new ArrayList<>();
    private final AtomicLong sequence = new AtomicLong();

    public PspSimulatorService(SimulatorSettings settings) {
        this.settings = settings;
    }

    public AuthorizationResponse authorize(AuthorizationRequest request, String idempotencyKey) {
        validateIdempotencyKey(idempotencyKey);
        String hash = hash(
                "AUTHORIZE",
                Long.toString(request.amountCents()),
                request.currency(),
                request.paymentToken(),
                request.reference());
        IdempotencyScope scope = new IdempotencyScope("AUTHORIZE", idempotencyKey);

        AuthorizationResponse replay = findReplay(scope, hash, "POST",
                "/psp/v1/authorizations", "AUTHORIZE", idempotencyKey,
                request.reference(), null);
        if (replay != null) {
            return replay;
        }

        Scenario scenario = ScenarioResolver.resolve(
                request.amountCents(), request.paymentToken());

        if (scenario == Scenario.TIMEOUT_LOST) {
            record("POST", "/psp/v1/authorizations", "AUTHORIZE", idempotencyKey,
                    request.reference(), null, 504, scenario);
            sleep(settings.timeoutDelayMs());
            throw new SimulatorException(
                    504, "psp_timeout", "The PSP did not process the request in time.");
        }

        if (scenario == Scenario.ERROR_500_ALWAYS) {
            record("POST", "/psp/v1/authorizations", "AUTHORIZE", idempotencyKey,
                    request.reference(), null, 500, scenario);
            throw internalError(scenario);
        }

        if (scenario == Scenario.INTERMITTENT_ERROR) {
            boolean fail;
            lock.lock();
            try {
                int count = intermittentCounters.merge(request.reference(), 1, Integer::sum);
                fail = count <= settings.intermittentFailures();
            } finally {
                lock.unlock();
            }
            if (fail) {
                record("POST", "/psp/v1/authorizations", "AUTHORIZE", idempotencyKey,
                        request.reference(), null, 500, scenario);
                throw internalError(scenario);
            }
        }

        if (settings.errorRate() > 0
                && ThreadLocalRandom.current().nextDouble() < settings.errorRate()) {
            record("POST", "/psp/v1/authorizations", "AUTHORIZE", idempotencyKey,
                    request.reference(), null, 500, Scenario.ERROR_500_ALWAYS);
            throw internalError(Scenario.ERROR_500_ALWAYS);
        }

        AuthorizationResponse created;
        lock.lock();
        try {
            StoredResponse existing = idempotency.get(scope);
            if (existing != null) {
                if (!existing.requestHash().equals(hash)) {
                    record("POST", "/psp/v1/authorizations", "AUTHORIZE", idempotencyKey,
                            request.reference(), null, 409, scenario);
                    throw idempotencyConflict();
                }
                created = existing.body();
            } else {
                if (byReference.containsKey(request.reference())) {
                    record("POST", "/psp/v1/authorizations", "AUTHORIZE", idempotencyKey,
                            request.reference(), null, 409, scenario);
                    throw new SimulatorException(
                            409,
                            "reference_conflict",
                            "An authorization already exists for reference "
                                    + request.reference() + ".");
                }
                Instant now = now();
                PspStatus status = scenario == Scenario.DECLINED
                        ? PspStatus.DECLINED
                        : PspStatus.AUTHORIZED;
                String declineCode = status == PspStatus.DECLINED
                        ? "insufficient_funds"
                        : null;
                PspAuthorization authorization = new PspAuthorization(
                        "psp_" + UUID.randomUUID(),
                        request.reference(),
                        request.amountCents(),
                        request.currency(),
                        request.paymentToken(),
                        status,
                        declineCode,
                        now,
                        now);
                byPspReference.put(authorization.pspReference(), authorization);
                byReference.put(authorization.reference(), authorization);
                created = authorization.toResponse();
                idempotency.put(scope, new StoredResponse(201, created, hash, scenario));
                record("POST", "/psp/v1/authorizations", "AUTHORIZE", idempotencyKey,
                        request.reference(), authorization.pspReference(), 201, scenario);
            }
        } finally {
            lock.unlock();
        }

        delay(scenario);
        if (scenario == Scenario.DELAYED_WEBHOOK || scenario == Scenario.DUPLICATE_WEBHOOK) {
            java.util.concurrent.CompletableFuture.runAsync(() -> {
                try {
                    if (scenario == Scenario.DELAYED_WEBHOOK) {
                        sleep(settings.webhookDelaySeconds() * 1000);
                    }
                    sendWebhook(created, request, scenario == Scenario.DUPLICATE_WEBHOOK);
                } catch (RuntimeException ex) {
                    // A falha de callback não muda o resultado da autorização já registrada.
                    record("POST", "/v1/webhooks/psp", "WEBHOOK", null,
                            request.reference(), created.pspReference(), 503, scenario);
                }
            });
        }
        return created;
    }

    public AuthorizationResponse capture(
            String pspReference, CaptureRequest request, String idempotencyKey) {
        validateIdempotencyKey(idempotencyKey);
        long requestedAmount = request.amountCents() == null ? -1 : request.amountCents();
        String hash = hash("CAPTURE", pspReference, Long.toString(requestedAmount));
        IdempotencyScope scope = new IdempotencyScope("CAPTURE", idempotencyKey);
        String path = "/psp/v1/authorizations/" + pspReference + "/captures";

        AuthorizationResponse result = findReplay(scope, hash, "POST", path,
                "CAPTURE", idempotencyKey, null, pspReference);
        if (result != null) {
            return result;
        }

        lock.lock();
        try {
            PspAuthorization authorization = findAuthorization(pspReference);
            if (authorization == null) {
                record("POST", path, "CAPTURE", idempotencyKey, null,
                        pspReference, 404, null);
                throw notFound(pspReference);
            }
            if (authorization.status() != PspStatus.AUTHORIZED) {
                record("POST", path, "CAPTURE", idempotencyKey,
                        authorization.reference(), pspReference, 409, null);
                throw invalidState(authorization.status(), "capture");
            }
            PspAuthorization captured = authorization.withStatus(PspStatus.CAPTURED, now());
            replace(captured);
            result = captured.toResponse();
            idempotency.put(scope, new StoredResponse(200, result, hash, Scenario.APPROVED));
            record("POST", path, "CAPTURE", idempotencyKey,
                    captured.reference(), pspReference, 200, null);
        } finally {
            lock.unlock();
        }

        delay(Scenario.APPROVED);
        return result;
    }

    public AuthorizationResponse cancel(
            String pspReference, CancellationRequest request, String idempotencyKey) {
        validateIdempotencyKey(idempotencyKey);
        String hash = hash("CANCEL", pspReference, request.reason());
        IdempotencyScope scope = new IdempotencyScope("CANCEL", idempotencyKey);
        String path = "/psp/v1/authorizations/" + pspReference + "/cancellations";

        AuthorizationResponse result = findReplay(scope, hash, "POST", path,
                "CANCEL", idempotencyKey, null, pspReference);
        if (result != null) {
            return result;
        }

        lock.lock();
        try {
            PspAuthorization authorization = findAuthorization(pspReference);
            if (authorization == null) {
                record("POST", path, "CANCEL", idempotencyKey, null,
                        pspReference, 404, null);
                throw notFound(pspReference);
            }
            if (authorization.status() != PspStatus.AUTHORIZED) {
                record("POST", path, "CANCEL", idempotencyKey,
                        authorization.reference(), pspReference, 409, null);
                throw invalidState(authorization.status(), "cancel");
            }
            PspAuthorization canceled = authorization.withStatus(PspStatus.CANCELED, now());
            replace(canceled);
            result = canceled.toResponse();
            idempotency.put(scope, new StoredResponse(200, result, hash, Scenario.APPROVED));
            record("POST", path, "CANCEL", idempotencyKey,
                    canceled.reference(), pspReference, 200, null);
        } finally {
            lock.unlock();
        }

        delay(Scenario.APPROVED);
        return result;
    }

    public AuthorizationResponse findByPspReference(String pspReference) {
        lock.lock();
        try {
            PspAuthorization authorization = byPspReference.get(pspReference);
            if (authorization == null) {
                record("GET", "/psp/v1/authorizations/" + pspReference, "GET",
                        null, null, pspReference, 404, null);
                throw notFound(pspReference);
            }
            record("GET", "/psp/v1/authorizations/" + pspReference, "GET",
                    null, authorization.reference(), pspReference, 200, null);
            delayWithoutLock();
            return authorization.toResponse();
        } finally {
            lock.unlock();
        }
    }

    public AuthorizationResponse findByReference(String reference) {
        lock.lock();
        try {
            PspAuthorization authorization = byReference.get(reference);
            if (authorization == null) {
                record("GET", "/psp/v1/authorizations/by-reference/" + reference,
                        "GET", null, reference, null, 404, null);
                throw new SimulatorException(
                        404,
                        "authorization_not_found",
                        "No authorization exists for reference " + reference + ".");
            }
            record("GET", "/psp/v1/authorizations/by-reference/" + reference,
                    "GET", null, reference, authorization.pspReference(), 200, null);
            delayWithoutLock();
            return authorization.toResponse();
        } finally {
            lock.unlock();
        }
    }

    public List<PspRequestLog> requests(String reference, int limit) {
        lock.lock();
        try {
            return requests.stream()
                    .filter(request -> reference == null
                            || reference.equals(request.reference()))
                    .sorted(Comparator.comparingLong(PspRequestLog::sequence).reversed())
                    .limit(limit)
                    .toList();
        } finally {
            lock.unlock();
        }
    }

    public void reset() {
        lock.lock();
        try {
            byPspReference.clear();
            byReference.clear();
            idempotency.clear();
            intermittentCounters.clear();
            requests.clear();
            sequence.set(0);
        } finally {
            lock.unlock();
        }
    }

    public SimulatorConfigResponse config() {
        return settings.snapshot();
    }

    public SimulatorConfigResponse updateLatency(long latencyMs) {
        settings.latencyMs(latencyMs);
        return settings.snapshot();
    }

    public SimulatorConfigResponse updateErrorRate(double errorRate) {
        settings.errorRate(errorRate);
        return settings.snapshot();
    }

    public SimulatorConfigResponse updateTimeoutDelay(long timeoutDelayMs) {
        settings.timeoutDelayMs(timeoutDelayMs);
        return settings.snapshot();
    }

    public SimulatorConfigResponse updateIntermittentFailures(int failures) {
        settings.intermittentFailures(failures);
        return settings.snapshot();
    }

    private AuthorizationResponse findReplay(
            IdempotencyScope scope,
            String hash,
            String method,
            String path,
            String operation,
            String idempotencyKey,
            String reference,
            String pspReference) {
        StoredResponse stored;
        lock.lock();
        try {
            stored = idempotency.get(scope);
            if (stored == null) {
                return null;
            }
            if (!stored.requestHash().equals(hash)) {
                record(method, path, operation, idempotencyKey, reference,
                        pspReference, 409, null);
                throw idempotencyConflict();
            }
        } finally {
            lock.unlock();
        }

        record(method, path, operation, idempotencyKey, reference,
                pspReference, stored.status(), stored.scenario());
        delay(stored.scenario());
        return stored.body();
    }

    private PspAuthorization findAuthorization(String pspReference) {
        return byPspReference.get(pspReference);
    }

    private void replace(PspAuthorization authorization) {
        byPspReference.put(authorization.pspReference(), authorization);
        byReference.put(authorization.reference(), authorization);
    }

    private void record(
            String method,
            String path,
            String operation,
            String idempotencyKey,
            String reference,
            String pspReference,
            int status,
            Scenario scenario) {
        lock.lock();
        try {
            requests.add(new PspRequestLog(
                    sequence.incrementAndGet(),
                    method,
                    path,
                    operation,
                    idempotencyKey,
                    reference,
                    pspReference,
                    status,
                    scenario == null ? null : scenario.name(),
                    now()));
        } finally {
            lock.unlock();
        }
    }

    private void delay(Scenario scenario) {
        long delay = scenario == Scenario.TIMEOUT
                ? settings.timeoutDelayMs()
                : settings.latencyMs();
        sleep(delay);
    }

    private void delayWithoutLock() {
        sleep(settings.latencyMs());
    }

    private void sendWebhook(AuthorizationResponse result, AuthorizationRequest request,
            boolean duplicate) {
        if (settings.webhookUrl().isBlank() || settings.webhookSecret().isBlank()) {
            throw new IllegalStateException("PSP webhook not configured");
        }
        String eventId = UUID.randomUUID().toString();
        String type = "DECLINED".equals(result.status())
                ? "payment.declined" : "payment.authorized";
        String occurredAt = now().toString();
        String body = "{\"event_id\":\"" + eventId + "\",\"event_type\":\"" + type
                + "\",\"occurred_at\":\"" + occurredAt + "\",\"schema_version\":1,\"data\":{"
                + "\"payment_id\":\"" + request.reference() + "\",\"psp_reference\":\""
                + result.pspReference() + "\",\"status\":\"" + result.status()
                + "\",\"amount_cents\":" + result.amountCents() + ",\"currency\":\""
                + result.currency() + "\"}}";
        long timestamp = Instant.now().getEpochSecond();
        String signature = sign(timestamp, body);
        int attempts = duplicate ? 2 : 1;
        try {
            HttpClient client = HttpClient.newHttpClient();
            for (int i = 0; i < attempts; i++) {
                HttpRequest httpRequest = HttpRequest.newBuilder(URI.create(settings.webhookUrl()))
                        .header("Content-Type", "application/json")
                        .header("X-PSP-Timestamp", Long.toString(timestamp))
                        .header("X-PSP-Signature", signature)
                        .POST(HttpRequest.BodyPublishers.ofString(body)).build();
                client.send(httpRequest, HttpResponse.BodyHandlers.discarding());
            }
        } catch (Exception ex) {
            throw new IllegalStateException("Could not deliver PSP webhook", ex);
        }
    }

    private String sign(long timestamp, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(settings.webhookSecret().getBytes(StandardCharsets.UTF_8),
                    "HmacSHA256"));
            return "v1=" + java.util.HexFormat.of().formatHex(mac.doFinal(
                    (timestamp + "." + body).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", ex);
        }
    }

    private static void sleep(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new SimulatorException(
                    503, "simulator_interrupted", "The simulator was interrupted.");
        }
    }

    private static void validateIdempotencyKey(String key) {
        if (key == null || !IDEMPOTENCY_KEY.matcher(key).matches()) {
            throw new SimulatorException(
                    400,
                    "invalid_idempotency_key",
                    "Idempotency-Key must have 1-255 characters [A-Za-z0-9._:-].");
        }
    }

    private static SimulatorException idempotencyConflict() {
        return new SimulatorException(
                409,
                "idempotency_conflict",
                "Idempotency-Key was already used with a different request.");
    }

    private static SimulatorException internalError(Scenario scenario) {
        return new SimulatorException(
                500,
                "psp_internal_error",
                "Simulated PSP internal error (" + scenario.name() + ").");
    }

    private static SimulatorException notFound(String pspReference) {
        return new SimulatorException(
                404,
                "authorization_not_found",
                "No authorization exists for " + pspReference + ".");
    }

    private static SimulatorException invalidState(PspStatus status, String operation) {
        return new SimulatorException(
                409,
                "invalid_authorization_state",
                "Cannot " + operation + " an authorization in status " + status + ".");
    }

    private static String hash(String... values) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String value : values) {
                digest.update((value == null ? "" : value).getBytes(StandardCharsets.UTF_8));
                digest.update((byte) '\n');
            }
            return java.util.HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available", ex);
        }
    }

    private static Instant now() {
        return Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    private record IdempotencyScope(String operation, String key) {
    }

    private record StoredResponse(
            int status,
            AuthorizationResponse body,
            String requestHash,
            Scenario scenario) {
    }
}
