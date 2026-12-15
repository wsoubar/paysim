package com.paysim.webhooks;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/** Claims deliveries in a short transaction and sends HTTP outside the transaction. */
@Component
public class WebhookDeliveryWorker {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactionTemplate;
    private final WebhookEndpointRepository endpoints;
    private final WebhookSecretCipher cipher;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final RestClient http;
    private final int maxAttempts;
    private final Duration initialBackoff;
    private final Duration maxBackoff;
    private final Duration timeout;
    private final boolean enabled;

    public WebhookDeliveryWorker(
            JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager,
            WebhookEndpointRepository endpoints,
            WebhookSecretCipher cipher,
            Clock clock,
            ObjectMapper mapper,
            @Value("${paysim.webhooks.retry.max-attempts:8}") int maxAttempts,
            @Value("${paysim.webhooks.retry.initial-backoff:PT1S}") Duration initialBackoff,
            @Value("${paysim.webhooks.retry.max-backoff:PT5M}") Duration maxBackoff,
            @Value("${paysim.webhooks.timeout:PT5S}") Duration timeout,
            @Value("${paysim.webhooks.enabled:true}") boolean enabled) {
        this.jdbc = jdbc;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.endpoints = endpoints;
        this.cipher = cipher;
        this.clock = clock;
        this.mapper = mapper;
        this.maxAttempts = maxAttempts;
        this.initialBackoff = initialBackoff;
        this.maxBackoff = maxBackoff;
        this.timeout = timeout;
        this.enabled = enabled;

        var requestFactory = new org.springframework.http.client.JdkClientHttpRequestFactory(
                java.net.http.HttpClient.newBuilder()
                        .followRedirects(java.net.http.HttpClient.Redirect.NEVER)
                        .connectTimeout(timeout)
                        .build());
        requestFactory.setReadTimeout(timeout);
        this.http = RestClient.builder().requestFactory(requestFactory).build();
    }

    @Scheduled(fixedDelayString="${paysim.webhooks.poll-delay:PT1S}")
    public void scheduledPoll() {
        if (enabled) poll();
    }

    public void poll() {
        for (int i = 0; i < 25; i++) {
            Claim claim = claim();
            if (claim == null) return;
            send(claim);
        }
    }

    private Claim claim() {
        return transactionTemplate.execute(status -> {
            UUID token = UUID.randomUUID();
            Instant now = clock.instant();
            String sql = """
                    WITH candidate AS (
                        SELECT id FROM webhook_delivery
                        WHERE delivered_at IS NULL AND exhausted_at IS NULL
                          AND next_attempt_at <= ? AND (claimed_at IS NULL OR claimed_at < ?)
                        ORDER BY next_attempt_at, id FOR UPDATE SKIP LOCKED LIMIT 1
                    )
                    UPDATE webhook_delivery d SET claim_token = ?, claimed_at = ?
                    FROM candidate c WHERE d.id = c.id
                    RETURNING d.id, d.endpoint_id, d.event_id, d.payload::text, d.attempts
                    """;
            var rows = jdbc.query(sql, (rs, row) -> new Claim(
                    rs.getLong(1), UUID.fromString(rs.getString(2)),
                    UUID.fromString(rs.getString(3)), mapper.readTree(rs.getString(4)),
                    rs.getInt(5), token),
                    java.sql.Timestamp.from(now),
                    java.sql.Timestamp.from(now.minus(timeout.multipliedBy(2))),
                    token, java.sql.Timestamp.from(now));
            return rows.isEmpty() ? null : rows.getFirst();
        });
    }

    private void send(Claim claim) {
        try {
            WebhookEndpoint endpoint = endpoints.findById(claim.endpointId).orElseThrow();
            String body = mapper.writeValueAsString(claim.payload);
            String timestamp = Long.toString(clock.instant().getEpochSecond());
            String secret = cipher.decrypt(endpoint.getSecretNonce(), endpoint.getSecretCiphertext());
            String signature = sign(secret, timestamp + "." + body);
            ResponseEntity<Void> response = http.post()
                    .uri(endpoint.getUrl())
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("X-Webhook-Id", claim.eventId.toString())
                    .header("X-Webhook-Timestamp", timestamp)
                    .header("X-Webhook-Signature", "v1=" + signature)
                    .body(body)
                    .retrieve()
                    .toBodilessEntity();
            if (response.getStatusCode().is2xxSuccessful()) {
                finish(claim, true, null);
            } else {
                retry(claim, "HTTP " + response.getStatusCode().value());
            }
        } catch (RestClientResponseException exception) {
            retry(claim, "HTTP " + exception.getStatusCode().value());
        } catch (Exception exception) {
            retry(claim, exception.getClass().getSimpleName());
        }
    }

    private void finish(Claim claim, boolean success, String error) {
        transactionTemplate.executeWithoutResult(status -> {
            Instant now = clock.instant();
            if (success) {
                jdbc.update("""
                        UPDATE webhook_delivery
                        SET delivered_at = ?, attempts = attempts + 1, claim_token = NULL, claimed_at = NULL
                        WHERE id = ? AND claim_token = ?
                        """, java.sql.Timestamp.from(now), claim.id, claim.token);
                return;
            }

            int attempts = claim.attempts + 1;
            boolean exhausted = attempts >= maxAttempts;
            long exponential = initialBackoff.toMillis() * (1L << Math.min(attempts - 1, 30));
            long capped = Math.min(maxBackoff.toMillis(), exponential);
            long delay = java.util.concurrent.ThreadLocalRandom.current()
                    .nextLong(Math.max(1, capped / 2), Math.max(2, capped + 1));
            jdbc.update("""
                    UPDATE webhook_delivery
                    SET attempts = ?, last_error = ?, exhausted_at = ?, next_attempt_at = ?,
                        claim_token = NULL, claimed_at = NULL
                    WHERE id = ? AND claim_token = ?
                    """, attempts, error,
                    exhausted ? java.sql.Timestamp.from(now) : null,
                    java.sql.Timestamp.from(now.plusMillis(delay)), claim.id, claim.token);
        });
    }

    private void retry(Claim claim, String error) {
        finish(claim, false, error);
    }

    private String sign(String secret, String text) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
    }

    private record Claim(long id, UUID endpointId, UUID eventId,
                         tools.jackson.databind.JsonNode payload, int attempts, UUID token) { }
}
