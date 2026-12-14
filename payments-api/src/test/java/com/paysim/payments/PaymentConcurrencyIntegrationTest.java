package com.paysim.payments;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;

import com.paysim.AbstractIntegrationTest;
import com.paysim.support.TestHttpClient;

import static org.assertj.core.api.Assertions.assertThat;

class PaymentConcurrencyIntegrationTest extends AbstractIntegrationTest {

    private static final int CONCURRENT_REQUESTS = 10;

    @Test
    void simultaneousRequestsWithTheSameKeyCreateExactlyOnePayment() throws Exception {
        CreatedMerchant merchant = createMerchant("Loja Concorrência");
        String key = "concurrent-key";
        String body = paymentBody(4_200, "tok_concurrent");

        List<TestHttpClient.Response> responses = runConcurrently(() -> api.post(
                "/v1/payments", body, idempotentHeaders(merchant.apiKey(), key)));

        assertThat(responses).hasSize(CONCURRENT_REQUESTS);
        assertThat(responses).allSatisfy(response ->
                assertThat(response.status()).as(response.body()).isEqualTo(201));

        long created = responses.stream()
                .filter(response -> !"true".equals(response.header("Idempotent-Replayed")))
                .count();
        assertThat(created).isEqualTo(1);

        String paymentId = responses.get(0).json().get("id").asText();
        assertThat(responses).allSatisfy(response -> {
            assertThat(response.json().get("id").asText()).isEqualTo(paymentId);
            assertThat(response.json().get("status").asText()).isEqualTo("AUTHORIZED");
        });

        Integer payments = jdbcTemplate.queryForObject(
                "select count(*) from payment where merchant_id = ?",
                Integer.class,
                merchant.id());
        assertThat(payments).isEqualTo(1);

        Integer idempotencyRows = jdbcTemplate.queryForObject(
                "select count(*) from payment_idempotency_key "
                        + "where merchant_id = ? and idempotency_key = ?",
                Integer.class,
                merchant.id(),
                key);
        assertThat(idempotencyRows).isEqualTo(1);

        Integer historyRows = jdbcTemplate.queryForObject(
                "select count(*) from payment_status_history where payment_id = ?",
                Integer.class,
                java.util.UUID.fromString(paymentId));
        assertThat(historyRows).isEqualTo(2);
    }

    @Test
    void simultaneousConflictingBodiesCreateOnePaymentAndOneConflict() throws Exception {
        CreatedMerchant merchant = createMerchant("Loja Concorrência Conflito");
        String key = "concurrent-conflict";
        String firstBody = paymentBody(100, "tok_first");
        String secondBody = paymentBody(200, "tok_second");

        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);

        try {
            Future<TestHttpClient.Response> first = executor.submit(() -> {
                ready.countDown();
                start.await();
                return api.post("/v1/payments", firstBody,
                        idempotentHeaders(merchant.apiKey(), key));
            });
            Future<TestHttpClient.Response> second = executor.submit(() -> {
                ready.countDown();
                start.await();
                return api.post("/v1/payments", secondBody,
                        idempotentHeaders(merchant.apiKey(), key));
            });

            ready.await();
            start.countDown();

            List<TestHttpClient.Response> responses = List.of(first.get(), second.get());
            assertThat(responses).extracting(TestHttpClient.Response::status)
                    .containsExactlyInAnyOrder(201, 422);

            Integer payments = jdbcTemplate.queryForObject(
                    "select count(*) from payment where merchant_id = ?",
                    Integer.class,
                    merchant.id());
            assertThat(payments).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    private static List<TestHttpClient.Response> runConcurrently(
            java.util.concurrent.Callable<TestHttpClient.Response> action) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(CONCURRENT_REQUESTS);
        CountDownLatch ready = new CountDownLatch(CONCURRENT_REQUESTS);
        CountDownLatch start = new CountDownLatch(1);

        try {
            List<Future<TestHttpClient.Response>> futures = new ArrayList<>();
            for (int i = 0; i < CONCURRENT_REQUESTS; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return action.call();
                }));
            }

            ready.await();
            start.countDown();

            List<TestHttpClient.Response> responses = new ArrayList<>();
            for (Future<TestHttpClient.Response> future : futures) {
                responses.add(future.get());
            }
            return responses;
        } finally {
            executor.shutdownNow();
        }
    }
}
