package com.paysim.payments;

import java.util.UUID;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.paysim.AbstractIntegrationTest;
import com.paysim.payments.application.PaymentApplicationService;
import com.paysim.payments.application.PaymentEventRecorder;
import com.paysim.payments.application.psp.PspGateway;
import com.paysim.payments.application.psp.PspGateway.PspAuthorizationCommand;
import com.paysim.payments.application.psp.PspGateway.PspCallResult;
import com.paysim.payments.application.psp.PspGateway.PspCancelCommand;
import com.paysim.payments.application.psp.PspGateway.PspStatus;
import com.paysim.payments.domain.PaymentStatus;
import com.paysim.support.TestHttpClient;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;

class PaymentPspFailureRecoveryIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private PaymentApplicationService paymentApplicationService;

    @MockitoSpyBean
    private PaymentEventRecorder eventRecorder;

    @MockitoSpyBean
    private PspGateway pspGateway;

    @Test
    void failureApplyingThePspResultLeavesPaymentPendingAndReconcileResolves() {
        CreatedMerchant merchant = createMerchant("Loja Falha Tx2");

        TestHttpClient.Response created = api.post(
                "/v1/payments", paymentBody(1_000, "tok_tx2_failure"),
                idempotentHeaders(merchant.apiKey(), "tx2-failure"));
        assertThat(created.status()).as(created.body()).isEqualTo(202);
        String paymentId = created.json().get("id").asText();
        Mockito.doThrow(new IllegalStateException("simulated result transaction failure"))
                .when(eventRecorder).recordTransition(
                        Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(
                    () -> paymentApplicationService.authorizePending(UUID.fromString(paymentId)))
                    .isInstanceOf(IllegalStateException.class);
        } finally {
            Mockito.doCallRealMethod().when(eventRecorder).recordTransition(
                    Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
            Mockito.clearInvocations(eventRecorder);
        }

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
    void postCommitsPendingAndWorkerCallsPspOutsideThePost() {
        CreatedMerchant merchant = createMerchant("Loja Sem Tx Aberta");

        // Delay maior que o read timeout de teste (PT0.5S): a autorização
        // termina em resultado desconhecido e o pagamento fica PENDING.
        PSP.stubFor(post(urlEqualTo("/psp/v1/authorizations"))
                .atPriority(1)
                .willReturn(json(201, authorizationBody("AUTHORIZED", null))
                        .withFixedDelay(1_500)));

        TestHttpClient.Response created = api.post(
                "/v1/payments", paymentBody(1_000, "tok_no_open_tx"),
                idempotentHeaders(merchant.apiKey(), "no-open-tx"));
        assertThat(created.status()).as(created.body()).isEqualTo(202);
        assertThat(created.json().get("status").asText()).isEqualTo("PENDING");
        PSP.verify(0, postRequestedFor(urlEqualTo("/psp/v1/authorizations")));

        paymentApplicationService.authorizePending(UUID.fromString(created.json().get("id").asText()));
        TestHttpClient.Response current = api.get(
                "/v1/payments/" + created.json().get("id").asText(),
                merchantHeaders(merchant.apiKey()));
        assertThat(current.json().get("status").asText()).isEqualTo("PENDING");
        assertThat(current.json().get("last_psp_error").asText()).isEqualTo("psp_timeout");

            // O PSP registrou a autorizacao antes do delay; a conciliacao resolve.
            PSP.stubFor(get(urlPathMatching("/psp/v1/authorizations/by-reference/.*"))
                    .atPriority(1)
                    .willReturn(json(200, authorizationBody("AUTHORIZED", null))));

        TestHttpClient.Response reconciled = api.post(
                "/v1/admin/payments/" + created.json().get("id").asText() + "/reconcile",
                "{}", adminHeaders());
        assertThat(reconciled.status()).as(reconciled.body()).isEqualTo(200);
        assertThat(reconciled.json().get("reconciled").asBoolean()).isTrue();
        assertThat(reconciled.json().get("payment").get("status").asText())
                .isEqualTo("AUTHORIZED");
    }

    @Test
    void pendingCancellationCannotRaceAuthorizationAndSameKeyCanRetryAfterRecovery() throws Exception {
        CreatedMerchant merchant = createMerchant("Loja Cancelamento Concorrente");
        TestHttpClient.Response created = api.post(
                "/v1/payments", paymentBody(1_000, "tok_cancel_auth_race"),
                idempotentHeaders(merchant.apiKey(), "cancel-auth-race-create"));
        assertThat(created.status()).as(created.body()).isEqualTo(202);
        UUID paymentId = UUID.fromString(created.json().get("id").asText());

        CountDownLatch pspCallStarted = new CountDownLatch(1);
        CountDownLatch releasePspCall = new CountDownLatch(1);
        AtomicInteger authorizationCalls = new AtomicInteger();
        AtomicInteger authorizationTransitions = new AtomicInteger();
        List<String> authorizationKeys = new CopyOnWriteArrayList<>();
        Mockito.doAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            PspAuthorizationCommand command = invocation.getArgument(0);
            authorizationKeys.add(command.pspIdempotencyKey());
            if (authorizationCalls.getAndIncrement() == 0) {
                pspCallStarted.countDown();
                if (!releasePspCall.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("test timed out waiting to release PSP call");
                }
            }
            return PspCallResult.resolved(
                    PspStatus.AUTHORIZED, DEFAULT_PSP_REFERENCE, null, List.of());
        }).when(pspGateway).authorize(Mockito.any(PspAuthorizationCommand.class));

        Mockito.doAnswer(invocation -> {
            PaymentStatus toStatus = invocation.getArgument(2);
            if (toStatus == PaymentStatus.AUTHORIZED
                    && authorizationTransitions.getAndIncrement() == 0) {
                throw new IllegalStateException("simulated local commit failure after PSP approval");
            }
            return invocation.callRealMethod();
        }).when(eventRecorder).recordTransition(
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<?> firstAttempt = executor.submit(
                    () -> paymentApplicationService.authorizePending(paymentId));
            assertThat(pspCallStarted.await(10, TimeUnit.SECONDS)).isTrue();

            TestHttpClient.Response rejectedCancel = api.post(
                    "/v1/payments/" + paymentId + "/cancel", "{}",
                    idempotentHeaders(merchant.apiKey(), "cancel-auth-race-retry"));
            assertThat(rejectedCancel.status()).as(rejectedCancel.body()).isEqualTo(409);
            assertThat(rejectedCancel.json().get("code").asText())
                    .isEqualTo("authorization_in_progress");
            assertThat(jdbcTemplate.queryForObject(
                    "select status from payment where id = ?", String.class, paymentId))
                    .isEqualTo("PENDING");
            assertThat(jdbcTemplate.queryForObject(
                    "select count(*) from payment_status_history where payment_id = ? and to_status = 'CANCELED'",
                    Integer.class, paymentId)).isZero();

            releasePspCall.countDown();
            org.assertj.core.api.Assertions.assertThatThrownBy(
                    () -> firstAttempt.get(10, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class)
                    .hasCauseInstanceOf(IllegalStateException.class);
        } finally {
            releasePspCall.countDown();
            Mockito.doCallRealMethod().when(eventRecorder).recordTransition(
                    Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
            executor.shutdownNow();
        }

        assertThat(jdbcTemplate.queryForObject(
                "select status from payment where id = ?", String.class, paymentId))
                .isEqualTo("PENDING");
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from outbox_event where aggregate_id = ? and event_type = 'payment.authorized'",
                Integer.class, paymentId)).isZero();

        paymentApplicationService.authorizePending(paymentId);
        assertThat(jdbcTemplate.queryForObject(
                "select status from payment where id = ?", String.class, paymentId))
                .isEqualTo("AUTHORIZED");
        assertThat(authorizationKeys).containsExactly(
                "auth-" + paymentId, "auth-" + paymentId);
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from payment_status_history where payment_id = ? and to_status = 'AUTHORIZED'",
                Integer.class, paymentId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from outbox_event where aggregate_id = ? and event_type = 'payment.authorized'",
                Integer.class, paymentId)).isEqualTo(1);

        TestHttpClient.Response canceled = api.post(
                "/v1/payments/" + paymentId + "/cancel", "{}",
                idempotentHeaders(merchant.apiKey(), "cancel-auth-race-retry"));
        assertThat(canceled.status()).as(canceled.body()).isEqualTo(200);
        assertThat(canceled.json().get("status").asText()).isEqualTo("CANCELED");
        Mockito.verify(pspGateway, Mockito.times(2))
                .authorize(Mockito.any(PspAuthorizationCommand.class));
        Mockito.verify(pspGateway, Mockito.times(1)).cancel(Mockito.any(PspCancelCommand.class));
    }
}
