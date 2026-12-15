package com.paysim.payments;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com.paysim.AbstractIntegrationTest;
import com.paysim.payments.application.PaymentApplicationService;
import com.paysim.payments.application.ProcessedPaymentEventStore;
import com.paysim.support.TestHttpClient;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.clearInvocations;

class PaymentAsyncCreationReplayIntegrationTest extends AbstractIntegrationTest {

    @MockitoSpyBean
    private ProcessedPaymentEventStore processedEventStore;

    @Autowired
    private PaymentApplicationService paymentApplicationService;

    @Test
    void replayAfterWorkerTransactionFailureReturnsSameAcceptedCommandWithoutCallingPspAgain() {
        CreatedMerchant merchant = createMerchant("Replay assíncrono L2");
        String key = "async-replay-l2";
        String body = paymentBody(1_000, "tok_async_replay_l2");
        AtomicBoolean failOnce = new AtomicBoolean(true);

        PSP.stubFor(post(urlEqualTo("/psp/v1/authorizations"))
                .atPriority(1)
                .willReturn(json(201, authorizationBody("AUTHORIZED", null))));

        doAnswer(invocation -> {
            Object inserted = invocation.callRealMethod();
            if (failOnce.getAndSet(false)) {
                throw new IllegalStateException("simulated failure after PSP response");
            }
            return inserted;
        }).when(processedEventStore).markProcessed(anyString(), any(UUID.class));

        TestHttpClient.Response first = api.post("/v1/payments", body,
                idempotentHeaders(merchant.apiKey(), key));
        assertThat(first.status()).as(first.body()).isEqualTo(202);
        assertThat(first.json().get("status").asText()).isEqualTo("PENDING");
        String firstLocation = first.header("Location");
        UUID paymentId = UUID.fromString(first.json().get("id").asText());
        UUID eventId = jdbcTemplate.queryForObject(
                "select event_id from outbox_event where aggregate_id = ? "
                        + "and event_type = 'payment.authorization_requested'",
                UUID.class, paymentId);
        assertThat(firstLocation).isEqualTo("/v1/payments/" + paymentId);
        PSP.verify(0, postRequestedFor(urlEqualTo("/psp/v1/authorizations")));

        assertThatThrownBy(() -> paymentApplicationService.authorizePending(paymentId, eventId))
                .hasRootCauseExactlyInstanceOf(IllegalStateException.class)
                .hasRootCauseMessage("simulated failure after PSP response");
        assertThat(jdbcTemplate.queryForObject("select status from payment where id = ?",
                String.class, paymentId)).isEqualTo("PENDING");
        assertThat(processedCount(eventId)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from outbox_event where aggregate_id = ? and event_type = 'payment.authorized'",
                Integer.class, paymentId)).isZero();

        doCallRealMethod().when(processedEventStore).markProcessed(anyString(), any(UUID.class));
        clearInvocations(processedEventStore);

        TestHttpClient.Response replay = api.post("/v1/payments", body,
                idempotentHeaders(merchant.apiKey(), key));
        assertThat(replay.status()).as(replay.body()).isEqualTo(202);
        assertThat(replay.json().get("id").asText()).isEqualTo(paymentId.toString());
        assertThat(replay.json().get("status").asText()).isEqualTo("PENDING");
        assertThat(replay.header("Location")).isEqualTo(firstLocation);
        assertThat(replay.header("Idempotent-Replayed")).isEqualTo("true");
        assertThat(replay.body()).isEqualTo(first.body());
        assertThat(jdbcTemplate.queryForObject("select count(*) from payment where id = ?",
                Integer.class, paymentId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from outbox_event where aggregate_id = ? and event_type = 'payment.authorization_requested'",
                Integer.class, paymentId)).isEqualTo(1);
        PSP.verify(1, postRequestedFor(urlEqualTo("/psp/v1/authorizations"))
                .withHeader("Idempotency-Key", equalTo("auth-" + paymentId)));

        assertThat(paymentApplicationService.authorizePending(paymentId, eventId)).isTrue();
        assertThat(jdbcTemplate.queryForObject("select status from payment where id = ?",
                String.class, paymentId)).isEqualTo("AUTHORIZED");
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from outbox_event where aggregate_id = ? and event_type = 'payment.authorized'",
                Integer.class, paymentId)).isEqualTo(1);
        assertThat(processedCount(eventId)).isEqualTo(1);
        PSP.verify(2, postRequestedFor(urlEqualTo("/psp/v1/authorizations"))
                .withHeader("Idempotency-Key", equalTo("auth-" + paymentId)));
    }

    private int processedCount(UUID eventId) {
        return jdbcTemplate.queryForObject(
                "select count(*) from payment_processed_event where consumer = 'payments-authorization' and event_id = ?",
                Integer.class, eventId);
    }
}
