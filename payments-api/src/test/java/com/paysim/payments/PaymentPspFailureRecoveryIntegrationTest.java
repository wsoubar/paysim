package com.paysim.payments;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com.paysim.AbstractIntegrationTest;
import com.paysim.payments.application.IdempotencyStore;
import com.paysim.support.TestHttpClient;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;

class PaymentPspFailureRecoveryIntegrationTest extends AbstractIntegrationTest {

    @MockitoSpyBean
    private IdempotencyStore idempotencyStore;

    @Test
    void failureApplyingThePspResultLeavesPaymentPendingAndReconcileResolves() {
        CreatedMerchant merchant = createMerchant("Loja Falha Tx2");

        // Falha ao gravar a resposta final da idempotência dentro da tx2
        // (TransactionTemplate que aplica o resultado do PSP). A tx2 inteira é
        // desfeita, mas a tx1 -- que criou o pagamento PENDING -- já commitou.
        // Espiar o repositório JPA não serve aqui: PaymentRepository é uma
        // interface e o spy não delega o método real; IdempotencyStore é uma
        // classe concreta, então o spy delega normalmente.
        Mockito.doThrow(new IllegalStateException("simulated tx2 failure"))
                .when(idempotencyStore)
                .complete(Mockito.any(), Mockito.anyInt(), Mockito.any());

        try {
            TestHttpClient.Response created = api.post(
                    "/v1/payments",
                    paymentBody(1_000, "tok_tx2_failure"),
                    idempotentHeaders(merchant.apiKey(), "tx2-failure"));

            assertThat(created.status()).as(created.body()).isEqualTo(500);
        } finally {
            Mockito.doCallRealMethod()
                    .when(idempotencyStore)
                    .complete(Mockito.any(), Mockito.anyInt(), Mockito.any());
            Mockito.clearInvocations(idempotencyStore);
        }

        String paymentId = jdbcTemplate.queryForObject(
                "select id::text from payment where merchant_id = ? limit 1",
                String.class,
                merchant.id());

        String status = jdbcTemplate.queryForObject(
                "select status from payment where id = ?",
                String.class,
                UUID.fromString(paymentId));
        assertThat(status).isEqualTo("PENDING");

        // O PSP aprovou antes da falha; a conciliação resolve sem nova autorização.
        PSP.stubFor(get(urlPathMatching("/psp/v1/authorizations/by-reference/.*"))
                .atPriority(1)
                .willReturn(json(200, authorizationBody("AUTHORIZED", null))));

        TestHttpClient.Response reconciled = api.post(
                "/v1/admin/payments/" + paymentId + "/reconcile",
                "{}",
                adminHeaders());

        assertThat(reconciled.status()).as(reconciled.body()).isEqualTo(200);
        assertThat(reconciled.json().get("reconciled").asBoolean()).isTrue();
        assertThat(reconciled.json().get("payment").get("status").asText())
                .isEqualTo("AUTHORIZED");

        PSP.verify(1, postRequestedFor(urlEqualTo("/psp/v1/authorizations")));
    }

    @Test
    void paymentIsCommittedPendingBeforeThePspCall() throws Exception {
        CreatedMerchant merchant = createMerchant("Loja Sem Tx Aberta");

        // Delay maior que o read timeout de teste (PT0.5S): a autorização
        // termina em resultado desconhecido e o pagamento fica PENDING.
        PSP.stubFor(post(urlEqualTo("/psp/v1/authorizations"))
                .atPriority(1)
                .willReturn(json(201, authorizationBody("AUTHORIZED", null))
                        .withFixedDelay(1_500)));

        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch started = new CountDownLatch(1);

        try {
            Future<TestHttpClient.Response> future = executor.submit(() -> {
                started.countDown();
                return api.post(
                        "/v1/payments",
                        paymentBody(1_000, "tok_no_open_tx"),
                        idempotentHeaders(merchant.apiKey(), "no-open-tx"));
            });

            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            Thread.sleep(400);

            // Durante a chamada lenta ao PSP, outra conexão ja enxerga o pagamento
            // PENDING: a tx1 foi commitada e nenhuma transacao segura o pool/banco.
            String statusDuringCall = pollStatus(merchant.id(), 3_000);
            assertThat(statusDuringCall).isEqualTo("PENDING");

            TestHttpClient.Response created = future.get(15, TimeUnit.SECONDS);
            assertThat(created.status()).as(created.body()).isEqualTo(201);
            assertThat(created.json().get("status").asText()).isEqualTo("PENDING");
            assertThat(created.json().get("last_psp_error").asText())
                    .isEqualTo("psp_timeout");

            // O PSP registrou a autorizacao antes do delay; a conciliacao resolve.
            PSP.stubFor(get(urlPathMatching("/psp/v1/authorizations/by-reference/.*"))
                    .atPriority(1)
                    .willReturn(json(200, authorizationBody("AUTHORIZED", null))));

            TestHttpClient.Response reconciled = api.post(
                    "/v1/admin/payments/" + created.json().get("id").asText() + "/reconcile",
                    "{}",
                    adminHeaders());
            assertThat(reconciled.status()).as(reconciled.body()).isEqualTo(200);
            assertThat(reconciled.json().get("reconciled").asBoolean()).isTrue();
            assertThat(reconciled.json().get("payment").get("status").asText())
                    .isEqualTo("AUTHORIZED");
        } finally {
            executor.shutdownNow();
        }
    }

    private String pollStatus(UUID merchantId, long timeoutMillis) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (System.nanoTime() < deadline) {
            List<String> statuses = jdbcTemplate.queryForList(
                    "select status from payment where merchant_id = ? limit 1",
                    String.class,
                    merchantId);
            if (!statuses.isEmpty()) {
                return statuses.get(0);
            }
            Thread.sleep(50);
        }
        return null;
    }
}
