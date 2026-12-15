package com.paysim.payments;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.paysim.AbstractIntegrationTest;
import com.paysim.payments.application.IdempotencyStore;
import com.paysim.support.TestHttpClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaymentIdempotencyIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private IdempotencyStore idempotencyStore;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    void replayReturnsTheStoredResponseWithoutCreatingAnotherPayment() {
        CreatedMerchant merchant = createMerchant("Loja Idempotente");
        String key = "idem-replay";
        String body = paymentBody(12_990, "tok_abc123");

        TestHttpClient.Response first = api.post(
                "/v1/payments", body, idempotentHeaders(merchant.apiKey(), key));
        TestHttpClient.Response second = api.post(
                "/v1/payments", body, idempotentHeaders(merchant.apiKey(), key));

        assertThat(first.status()).as(first.body()).isEqualTo(202);
        assertThat(first.header("Idempotent-Replayed")).isNull();

        assertThat(second.status()).as(second.body()).isEqualTo(202);
        assertThat(second.header("Idempotent-Replayed")).isEqualTo("true");
        assertThat(second.body()).isEqualTo(first.body());
        assertThat(second.json().get("id").asText())
                .isEqualTo(first.json().get("id").asText());

        assertThat(paymentCount(merchant.id())).isEqualTo(1);
        assertThat(idempotencyCount(merchant.id(), key)).isEqualTo(1);
        assertThat(historyCount(first.json().get("id").asText())).isEqualTo(1);
    }

    @Test
    void replaysPreviouslyStoredSynchronousResponse() {
        CreatedMerchant merchant = createMerchant("Loja Replay Legado");
        String key = "legacy-replay";
        String body = paymentBody(1_000, "tok_legacy_replay");
        TestHttpClient.Response accepted = api.post(
                "/v1/payments", body, idempotentHeaders(merchant.apiKey(), key));
        authorizePayment(accepted);
        String paymentPath = accepted.header("Location");
        String legacyBody = api.get(paymentPath, merchantHeaders(merchant.apiKey())).body();
        jdbcTemplate.update(
                "update payment_idempotency_key set response_status = 201, response_body = ? "
                        + "where merchant_id = ? and idempotency_key = ?",
                legacyBody, merchant.id(), key);

        TestHttpClient.Response replay = api.post(
                "/v1/payments", body, idempotentHeaders(merchant.apiKey(), key));

        assertThat(replay.status()).isEqualTo(201);
        assertThat(replay.body()).isEqualTo(legacyBody);
        assertThat(replay.header("Idempotent-Replayed")).isEqualTo("true");
        assertThat(replay.header("Location")).isNull();
        assertThat(paymentCount(merchant.id())).isEqualTo(1);
    }

    @Test
    void replayedBodyMatchesASubsequentReadExactly() {
        CreatedMerchant merchant = createMerchant("Loja Precisão");
        String key = "idem-timestamp-precision";
        String body = paymentBody(8_700, "tok_precision");

        TestHttpClient.Response first = api.post(
                "/v1/payments", body, idempotentHeaders(merchant.apiKey(), key));
        assertThat(first.status()).as(first.body()).isEqualTo(202);

        String createdAt = first.json().get("created_at").asText();
        assertThat(java.time.Instant.parse(createdAt).getNano() % 1_000).isZero();

        TestHttpClient.Response replay = api.post(
                "/v1/payments", body, idempotentHeaders(merchant.apiKey(), key));
        TestHttpClient.Response fetched = api.get(
                "/v1/payments/" + first.json().get("id").asText(),
                merchantHeaders(merchant.apiKey()));

        assertThat(replay.header("Idempotent-Replayed")).isEqualTo("true");
        assertThat(fetched.status()).isEqualTo(200);
        assertThat(replay.body()).isEqualTo(first.body());
        assertThat(fetched.body()).isEqualTo(first.body());
    }

    @Test
    void sameKeyWithDifferentBodyReturns422AndKeepsTheOriginalPayment() {
        CreatedMerchant merchant = createMerchant("Loja Conflito");
        String key = "idem-conflict";

        TestHttpClient.Response first = api.post(
                "/v1/payments",
                paymentBody(100, "tok_first"),
                idempotentHeaders(merchant.apiKey(), key));

        TestHttpClient.Response conflict = api.post(
                "/v1/payments",
                paymentBody(200, "tok_second"),
                idempotentHeaders(merchant.apiKey(), key));

        assertThat(first.status()).isEqualTo(202);
        assertThat(conflict.status()).isEqualTo(422);
        assertThat(conflict.json().get("code").asText()).isEqualTo("idempotency_conflict");

        assertThat(paymentCount(merchant.id())).isEqualTo(1);

        TestHttpClient.Response replay = api.post(
                "/v1/payments",
                paymentBody(100, "tok_first"),
                idempotentHeaders(merchant.apiKey(), key));
        assertThat(replay.status()).isEqualTo(202);
        assertThat(replay.header("Idempotent-Replayed")).isEqualTo("true");
        assertThat(replay.json().get("id").asText())
                .isEqualTo(first.json().get("id").asText());
    }

    @Test
    void theSameKeyIsIndependentPerMerchant() {
        CreatedMerchant first = createMerchant("Loja Chave A");
        CreatedMerchant second = createMerchant("Loja Chave B");
        String key = "shared-key";
        String body = paymentBody(500, "tok_shared");

        TestHttpClient.Response firstResponse = api.post(
                "/v1/payments", body, idempotentHeaders(first.apiKey(), key));
        TestHttpClient.Response secondResponse = api.post(
                "/v1/payments", body, idempotentHeaders(second.apiKey(), key));

        assertThat(firstResponse.status()).isEqualTo(202);
        assertThat(secondResponse.status()).isEqualTo(202);
        assertThat(secondResponse.header("Idempotent-Replayed")).isNull();
        assertThat(secondResponse.json().get("id").asText())
                .isNotEqualTo(firstResponse.json().get("id").asText());

        assertThat(paymentCount(first.id())).isEqualTo(1);
        assertThat(paymentCount(second.id())).isEqualTo(1);
    }

    @Test
    void anExpiredKeyCanBeReusedWithADifferentBody() {
        CreatedMerchant merchant = createMerchant("Loja Expirada");
        String key = "idem-expired";

        TestHttpClient.Response first = api.post(
                "/v1/payments",
                paymentBody(100, "tok_old"),
                idempotentHeaders(merchant.apiKey(), key));
        assertThat(first.status()).isEqualTo(202);

        expire(merchant.id(), key);

        TestHttpClient.Response reused = api.post(
                "/v1/payments",
                paymentBody(900, "tok_new"),
                idempotentHeaders(merchant.apiKey(), key));

        assertThat(reused.status()).as(reused.body()).isEqualTo(202);
        assertThat(reused.header("Idempotent-Replayed")).isNull();
        assertThat(reused.json().get("id").asText())
                .isNotEqualTo(first.json().get("id").asText());
        assertThat(reused.json().get("amount_cents").asLong()).isEqualTo(900);

        assertThat(paymentCount(merchant.id())).isEqualTo(2);
        assertThat(idempotencyCount(merchant.id(), key)).isEqualTo(1);

        String storedBody = jdbcTemplate.queryForObject(
                "select response_body from payment_idempotency_key "
                        + "where merchant_id = ? and idempotency_key = ?",
                String.class,
                merchant.id(),
                key);
        assertThat(storedBody).contains("\"amount_cents\":900");

        TestHttpClient.Response replay = api.post(
                "/v1/payments",
                paymentBody(900, "tok_new"),
                idempotentHeaders(merchant.apiKey(), key));
        assertThat(replay.header("Idempotent-Replayed")).isEqualTo("true");
        assertThat(replay.json().get("id").asText())
                .isEqualTo(reused.json().get("id").asText());
    }

    @Test
    void aFailedTransactionAfterReservationReleasesTheKeyForRetry() {
        CreatedMerchant merchant = createMerchant("Loja Rollback");
        String key = "idem-failure";
        Instant now = Instant.now();

        TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);

        assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(status -> {
            idempotencyStore.reserve(
                    UUID.randomUUID(),
                    merchant.id(),
                    key,
                    "CREATE_PAYMENT",
                    "a".repeat(64),
                    UUID.randomUUID(),
                    now,
                    now.plusSeconds(3_600));
            throw new IllegalStateException("simulated failure after reservation");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(idempotencyStore.find(merchant.id(), "CREATE_PAYMENT", key)).isEmpty();
        assertThat(paymentCount(merchant.id())).isZero();

        TestHttpClient.Response retry = api.post(
                "/v1/payments",
                paymentBody(700, "tok_retry"),
                idempotentHeaders(merchant.apiKey(), key));

        assertThat(retry.status()).as(retry.body()).isEqualTo(202);
        assertThat(retry.header("Idempotent-Replayed")).isNull();
        assertThat(paymentCount(merchant.id())).isEqualTo(1);
        assertThat(idempotencyCount(merchant.id(), key)).isEqualTo(1);
    }

    @Test
    void concurrentReuseOfAnExpiredKeyCreatesExactlyOnePayment() throws Exception {
        CreatedMerchant merchant = createMerchant("Loja Corrida Expirada");
        String key = "idem-expired-race";

        TestHttpClient.Response old = api.post(
                "/v1/payments",
                paymentBody(100, "tok_old_race"),
                idempotentHeaders(merchant.apiKey(), key));
        assertThat(old.status()).isEqualTo(202);
        expire(merchant.id(), key);

        String newBody = paymentBody(1_234, "tok_new_race");
        List<TestHttpClient.Response> responses = runConcurrently(
                8, () -> api.post(
                        "/v1/payments", newBody, idempotentHeaders(merchant.apiKey(), key)));

        assertThat(responses).allSatisfy(response ->
                assertThat(response.status()).as(response.body()).isEqualTo(202));
        assertThat(responses.stream()
                .filter(response -> !"true".equals(response.header("Idempotent-Replayed")))
                .count()).isEqualTo(1);

        String newPaymentId = responses.get(0).json().get("id").asText();
        assertThat(responses).allSatisfy(response ->
                assertThat(response.json().get("id").asText()).isEqualTo(newPaymentId));

        assertThat(paymentCount(merchant.id())).isEqualTo(2);
        assertThat(idempotencyCount(merchant.id(), key)).isEqualTo(1);
    }

    private void expire(UUID merchantId, String key) {
        jdbcTemplate.update(
                "update payment_idempotency_key set expires_at = ? "
                        + "where merchant_id = ? and idempotency_key = ?",
                Timestamp.from(Instant.now().minusSeconds(3_600)),
                merchantId,
                key);
    }

    private int paymentCount(UUID merchantId) {
        return jdbcTemplate.queryForObject(
                "select count(*) from payment where merchant_id = ?",
                Integer.class,
                merchantId);
    }

    private int idempotencyCount(UUID merchantId, String key) {
        return jdbcTemplate.queryForObject(
                "select count(*) from payment_idempotency_key "
                        + "where merchant_id = ? and idempotency_key = ?",
                Integer.class,
                merchantId,
                key);
    }

    private int historyCount(String paymentId) {
        return jdbcTemplate.queryForObject(
                "select count(*) from payment_status_history where payment_id = ?",
                Integer.class,
                UUID.fromString(paymentId));
    }

    private static List<TestHttpClient.Response> runConcurrently(
            int tasks, Callable<TestHttpClient.Response> action) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(tasks);
        CountDownLatch ready = new CountDownLatch(tasks);
        CountDownLatch start = new CountDownLatch(1);

        try {
            List<Future<TestHttpClient.Response>> futures = new java.util.ArrayList<>();
            for (int i = 0; i < tasks; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return action.call();
                }));
            }

            ready.await();
            start.countDown();

            List<TestHttpClient.Response> responses = new java.util.ArrayList<>();
            for (Future<TestHttpClient.Response> future : futures) {
                responses.add(future.get());
            }
            return responses;
        } finally {
            executor.shutdownNow();
        }
    }
}
