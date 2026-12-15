package com.paysim.payments;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.paysim.AbstractIntegrationTest;
import com.paysim.payments.application.PaymentApplicationService;
import com.paysim.payments.application.psp.PspGateway;
import com.paysim.payments.application.psp.PspGateway.PspAuthorizationCommand;
import com.paysim.payments.application.psp.PspGateway.PspCallResult;
import com.paysim.payments.application.psp.PspGateway.PspStatus;
import com.paysim.support.TestHttpClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;

class PaymentAuthorizationWorkerIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private PaymentApplicationService paymentApplicationService;

    @MockitoSpyBean
    private PspGateway pspGateway;

    @Test
    void authorizesPendingWithoutTransactionAndStoresResultAndOutboxAtomically() {
        CreatedMerchant merchant = createMerchant("Worker sem transação");
        AtomicInteger calls = new AtomicInteger();
        doAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            PspAuthorizationCommand command = invocation.getArgument(0);
            calls.incrementAndGet();
            assertThat(command.pspIdempotencyKey()).isEqualTo("auth-" + command.paymentId());
            return PspCallResult.resolved(PspStatus.AUTHORIZED, "psp_worker_auth", null, List.of());
        }).when(pspGateway).authorize(any(PspAuthorizationCommand.class));

        TestHttpClient.Response created = api.post("/v1/payments",
                paymentBody(1_000, "tok_worker_auth"),
                idempotentHeaders(merchant.apiKey(), "worker-unknown"));
        assertThat(created.status()).as(created.body()).isEqualTo(202);
        UUID paymentId = UUID.fromString(created.json().get("id").asText());
        assertThat(created.json().get("status").asText()).isEqualTo("PENDING");
        assertThat(calls).hasValue(0);

        UUID eventId = authorizationRequestId(paymentId);
        assertThat(paymentApplicationService.authorizePending(paymentId, eventId)).isTrue();
        assertThat(paymentApplicationService.authorizePending(paymentId, eventId)).isTrue();

        assertThat(jdbcTemplate.queryForObject(
                "select status from payment where id = ?", String.class, paymentId))
                .isEqualTo("AUTHORIZED");
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from payment_status_history where payment_id = ? and to_status = 'AUTHORIZED'",
                Integer.class, paymentId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from outbox_event where aggregate_id = ? and event_type = 'payment.authorized'",
                Integer.class, paymentId)).isEqualTo(1);
        assertThat(calls).hasValue(1);
        verify(pspGateway).authorize(any(PspAuthorizationCommand.class));
        assertThat(processedCount(eventId)).isEqualTo(1);
    }

    @Test
    void unknownWorkerResultKeepsPendingAndDoesNotCreateFalseTransitionEvent() {
        CreatedMerchant merchant = createMerchant("Worker unknown");
        doAnswer(invocation -> PspCallResult.unknown("timeout", "unknown", List.of()))
                .when(pspGateway).authorize(any(PspAuthorizationCommand.class));
        TestHttpClient.Response created = api.post("/v1/payments",
                paymentBody(1_000, "tok_worker_unknown"),
                idempotentHeaders(merchant.apiKey(), "worker-unknown-only"));
        assertThat(created.status()).as(created.body()).isEqualTo(202);
        UUID paymentId = UUID.fromString(created.json().get("id").asText());

        UUID eventId = authorizationRequestId(paymentId);
        assertThat(paymentApplicationService.authorizePending(paymentId, eventId)).isFalse();
        assertThat(processedCount(eventId)).isZero();

        assertThat(jdbcTemplate.queryForObject(
                "select status from payment where id = ?", String.class, paymentId))
                .isEqualTo("PENDING");
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from payment_status_history where payment_id = ?",
                Integer.class, paymentId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "select event_type from outbox_event where aggregate_id = ?",
                String.class, paymentId)).isEqualTo("payment.authorization_requested");

        doAnswer(invocation -> PspCallResult.unavailable("circuit_open", "open", List.of()))
                .when(pspGateway).authorize(any(PspAuthorizationCommand.class));
        assertThat(paymentApplicationService.authorizePending(paymentId, eventId)).isFalse();
        assertThat(processedCount(eventId)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "select status from payment where id = ?", String.class, paymentId))
                .isEqualTo("PENDING");

        doAnswer(invocation ->
                PspCallResult.resolved(PspStatus.AUTHORIZED, "psp_worker_retry", null, List.of()))
                .when(pspGateway).authorize(any(PspAuthorizationCommand.class));
        assertThat(paymentApplicationService.authorizePending(paymentId, eventId)).isTrue();
        assertThat(processedCount(eventId)).isEqualTo(1);
    }

    private UUID authorizationRequestId(UUID paymentId) {
        return jdbcTemplate.queryForObject(
                "select event_id from outbox_event where aggregate_id = ? and event_type = 'payment.authorization_requested'",
                UUID.class, paymentId);
    }

    private int processedCount(UUID eventId) {
        return jdbcTemplate.queryForObject(
                "select count(*) from payment_processed_event where consumer = 'payments-authorization' and event_id = ?",
                Integer.class, eventId);
    }
}
