package com.paysim.payments;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.paysim.AbstractIntegrationTest;
import com.paysim.payments.application.PaymentApplicationService;
import com.paysim.payments.application.PendingPaymentReconciliationScheduler;
import com.paysim.payments.application.psp.PspGateway;
import com.paysim.payments.application.psp.PspGateway.PspAuthorizationCommand;
import com.paysim.payments.application.psp.PspGateway.PspAuthorizationSnapshot;
import com.paysim.payments.application.psp.PspGateway.PspCallResult;
import com.paysim.payments.application.psp.PspGateway.PspCaptureCommand;
import com.paysim.payments.application.psp.PspGateway.PspLookupResult;
import com.paysim.payments.application.psp.PspGateway.PspStatus;
import com.paysim.support.TestHttpClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@TestPropertySource(properties = "paysim.payments.reconciliation.batch-size=1")
class PaymentReconciliationSweepIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private PaymentApplicationService paymentService;

    @Autowired
    private PendingPaymentReconciliationScheduler scheduler;

    @MockitoSpyBean
    private PspGateway pspGateway;

    @Test
    void sweepRecoversOldPendingFromPspAndLeavesNewPaymentAlone() {
        CreatedMerchant merchant = createMerchant("Varredura de pagamentos");
        UUID missing = createPending(merchant, "sweep-missing");
        UUID old = createPending(merchant, "sweep-old");
        UUID fresh = createPending(merchant, "sweep-fresh");
        jdbcTemplate.update("update payment set created_at = current_timestamp - interval '2 hours' where id = ?",
                missing);
        age(old);

        doReturn(PspLookupResult.missing(List.of())).when(pspGateway).findByReference(missing);
        doAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            return PspLookupResult.found(
                    new PspAuthorizationSnapshot("psp_recovered", PspStatus.AUTHORIZED, null), List.of());
        }).when(pspGateway).findByReference(old);

        sweep();
        sweep();

        assertThat(status(old)).isEqualTo("AUTHORIZED");
        assertThat(status(missing)).isEqualTo("PENDING");
        assertThat(status(fresh)).isEqualTo("PENDING");
        assertThat(eventCount(old, "payment.authorized")).isEqualTo(1);
        verify(pspGateway).findByReference(old);
        verify(pspGateway, never()).findByReference(fresh);
        verify(pspGateway, never()).authorize(any(PspAuthorizationCommand.class));
    }

    @ParameterizedTest
    @EnumSource(value = PspStatus.class, names = {"CAPTURED", "CANCELED"})
    void sweepAppliesPspSnapshotToPendingPayment(PspStatus pspStatus) {
        CreatedMerchant merchant = createMerchant("Varredura de " + pspStatus);
        UUID paymentId = createPending(merchant, "sweep-" + pspStatus.name());
        age(paymentId);
        doReturn(PspLookupResult.found(
                new PspAuthorizationSnapshot("psp_recovered", pspStatus, null), List.of()))
                .when(pspGateway).findByReference(paymentId);

        sweep();

        assertThat(status(paymentId)).isEqualTo(pspStatus.name());
        String terminalEvent = pspStatus == PspStatus.CAPTURED ? "payment.captured" : "payment.canceled";
        assertThat(eventCount(paymentId, terminalEvent)).isEqualTo(1);
        assertThat(eventCount(paymentId, "payment.authorized"))
                .isEqualTo(pspStatus == PspStatus.CAPTURED ? 1 : 0);
    }

    @Test
    void workerWinMakesConcurrentSweepAndManualLookupHarmless() throws Exception {
        CreatedMerchant merchant = createMerchant("Varredura concorrente");
        UUID paymentId = createPending(merchant, "sweep-race");
        age(paymentId);
        CountDownLatch lookupsStarted = new CountDownLatch(2);
        CountDownLatch workerCommitted = new CountDownLatch(1);
        doAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            lookupsStarted.countDown();
            assertThat(workerCommitted.await(10, TimeUnit.SECONDS)).isTrue();
            return PspLookupResult.unavailable("psp_timeout", List.of());
        }).when(pspGateway).findByReference(paymentId);
        doReturn(PspCallResult.resolved(PspStatus.AUTHORIZED, "psp_worker_won", null, List.of()))
                .when(pspGateway).authorize(any(PspAuthorizationCommand.class));

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            var scheduled = executor.submit(this::sweep);
            var manual = executor.submit(() ->
                    api.post("/v1/admin/payments/" + paymentId + "/reconcile", "{}", adminHeaders()));
            assertThat(lookupsStarted.await(10, TimeUnit.SECONDS)).isTrue();
            paymentService.authorizePending(paymentId);
            workerCommitted.countDown();

            scheduled.get(10, TimeUnit.SECONDS);
            TestHttpClient.Response reconciled = manual.get(10, TimeUnit.SECONDS);
            assertThat(reconciled.status()).as(reconciled.body()).isEqualTo(200);
            assertThat(reconciled.json().get("reconciled").asBoolean()).isFalse();
            assertThat(reconciled.json().at("/payment/status").asText()).isEqualTo("AUTHORIZED");
        } finally {
            workerCommitted.countDown();
            executor.shutdownNow();
        }

        assertThat(status(paymentId)).isEqualTo("AUTHORIZED");
        assertThat(jdbcTemplate.queryForObject(
                "select last_psp_error from payment where id = ?", String.class, paymentId)).isNull();
        assertThat(eventCount(paymentId, "payment.authorized")).isEqualTo(1);
    }

    @Test
    void reconcileKeepsAuthorizedWhenUnknownCaptureDidNotTakeEffect() {
        CreatedMerchant merchant = createMerchant("Conciliação sem captura");
        UUID paymentId = createPending(merchant, "sweep-unknown-capture");
        paymentService.authorizePending(paymentId);
        doReturn(PspCallResult.unknown("psp_timeout", "read timeout", List.of()))
                .when(pspGateway).capture(any(PspCaptureCommand.class));
        doReturn(PspLookupResult.found(
                new PspAuthorizationSnapshot(DEFAULT_PSP_REFERENCE, PspStatus.AUTHORIZED, null), List.of()))
                .when(pspGateway).findByReference(paymentId);

        TestHttpClient.Response capture = api.post("/v1/payments/" + paymentId + "/capture", "{}",
                idempotentHeaders(merchant.apiKey(), "capture-unknown"));
        assertThat(capture.status()).as(capture.body()).isEqualTo(202);
        TestHttpClient.Response reconciled = api.post(
                "/v1/admin/payments/" + paymentId + "/reconcile", "{}", adminHeaders());

        assertThat(reconciled.status()).as(reconciled.body()).isEqualTo(200);
        assertThat(reconciled.json().get("reason").asText()).isEqualTo("no_state_change");
        assertThat(status(paymentId)).isEqualTo("AUTHORIZED");
        assertThat(eventCount(paymentId, "payment.captured")).isZero();
    }

    @Test
    void reconcileRepairsMissingPspReferenceOnAuthorizedPaymentWithoutNewTransition() {
        CreatedMerchant merchant = createMerchant("Authorized legado sem referência");
        UUID paymentId = createPending(merchant, "sweep-authorized-missing-reference");
        paymentService.authorizePending(paymentId);
        jdbcTemplate.update("update payment set psp_reference = null where id = ?", paymentId);
        doReturn(PspLookupResult.found(
                new PspAuthorizationSnapshot(DEFAULT_PSP_REFERENCE, PspStatus.AUTHORIZED, null), List.of()))
                .when(pspGateway).findByReference(paymentId);

        TestHttpClient.Response reconciled = api.post(
                "/v1/admin/payments/" + paymentId + "/reconcile", "{}", adminHeaders());

        assertThat(reconciled.status()).as(reconciled.body()).isEqualTo(200);
        assertThat(reconciled.json().get("reconciled").asBoolean()).isFalse();
        assertThat(reconciled.json().get("reason").asText()).isEqualTo("no_state_change");
        assertThat(jdbcTemplate.queryForObject(
                "select psp_reference from payment where id = ?", String.class, paymentId))
                .isEqualTo(DEFAULT_PSP_REFERENCE);
        assertThat(eventCount(paymentId, "payment.authorized")).isEqualTo(1);
    }

    private void sweep() {
        scheduler.scanOnce();
    }

    private UUID createPending(CreatedMerchant merchant, String key) {
        TestHttpClient.Response response = api.post("/v1/payments",
                paymentBody(1_000, "tok_sweep_test"), idempotentHeaders(merchant.apiKey(), key));
        assertThat(response.status()).as(response.body()).isEqualTo(202);
        return UUID.fromString(response.json().get("id").asText());
    }

    private void age(UUID paymentId) {
        jdbcTemplate.update("update payment set created_at = current_timestamp - interval '1 hour' where id = ?",
                paymentId);
    }

    private String status(UUID paymentId) {
        return jdbcTemplate.queryForObject("select status from payment where id = ?", String.class, paymentId);
    }

    private int eventCount(UUID paymentId, String eventType) {
        return jdbcTemplate.queryForObject(
                "select count(*) from outbox_event where aggregate_id = ? and event_type = ?",
                Integer.class, paymentId, eventType);
    }
}
