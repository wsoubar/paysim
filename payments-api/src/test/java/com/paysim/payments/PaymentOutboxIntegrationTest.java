package com.paysim.payments;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com.paysim.AbstractIntegrationTest;
import com.paysim.payments.application.IdempotencyStore;
import com.paysim.support.TestHttpClient;

import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Transactional outbox (1.1): o evento de resultado é gravado na mesma
 * transação da transição efetiva — commit persiste pagamento, histórico e
 * evento juntos; rollback desfaz os três.
 */
class PaymentOutboxIntegrationTest extends AbstractIntegrationTest {

    @MockitoSpyBean
    private IdempotencyStore idempotencyStore;

    @Test
    void commitPersistsAuthorizedTransitionAndEvent() {
        CreatedMerchant merchant = createMerchant("Loja Outbox Commit");

        TestHttpClient.Response created = api.post(
                "/v1/payments",
                paymentBody(1_000, "tok_outbox_commit"),
                idempotentHeaders(merchant.apiKey(), "outbox-commit"));

        assertThat(created.status()).as(created.body()).isEqualTo(201);
        assertThat(created.json().get("status").asText()).isEqualTo("AUTHORIZED");
        String paymentId = created.json().get("id").asText();

        assertThat(countEvents(paymentId, "payment.authorized")).isEqualTo(1);
        assertThat(countEvents(paymentId, "payment.captured")).isZero();
        assertThat(countEvents(paymentId, "payment.canceled")).isZero();

        String envelopeType = jdbcTemplate.queryForObject(
                "select payload->>'event_type' from outbox_event where aggregate_id = ?",
                String.class, UUID.fromString(paymentId));
        assertThat(envelopeType).isEqualTo("payment.authorized");

        Integer schemaVersion = jdbcTemplate.queryForObject(
                "select (payload->>'schema_version')::int from outbox_event "
                        + "where aggregate_id = ?",
                Integer.class, UUID.fromString(paymentId));
        assertThat(schemaVersion).isEqualTo(1);

        String dataStatus = jdbcTemplate.queryForObject(
                "select payload->'data'->>'status' from outbox_event where aggregate_id = ?",
                String.class, UUID.fromString(paymentId));
        assertThat(dataStatus).isEqualTo("AUTHORIZED");

        Integer unpublished = jdbcTemplate.queryForObject(
                "select count(*) from outbox_event "
                        + "where aggregate_id = ? and published_at is null",
                Integer.class, UUID.fromString(paymentId));
        assertThat(unpublished).isEqualTo(1);
    }

    @Test
    void declinedTransitionEmitsDeclinedEvent() {
        CreatedMerchant merchant = createMerchant("Loja Outbox Declined");

        PSP.stubFor(post(urlEqualTo("/psp/v1/authorizations"))
                .atPriority(1)
                .willReturn(json(201, authorizationBody("DECLINED", "insufficient_funds"))));

        TestHttpClient.Response created = api.post(
                "/v1/payments",
                paymentBody(1_005, "tok_outbox_declined"),
                idempotentHeaders(merchant.apiKey(), "outbox-declined"));

        assertThat(created.status()).as(created.body()).isEqualTo(201);
        assertThat(created.json().get("status").asText()).isEqualTo("DECLINED");
        String paymentId = created.json().get("id").asText();

        assertThat(countEvents(paymentId, "payment.declined")).isEqualTo(1);
        assertThat(countEvents(paymentId, "payment.authorized")).isZero();
    }

    @Test
    void rollbackUndoesTransitionAndEvent() {
        CreatedMerchant merchant = createMerchant("Loja Outbox Rollback");

        // Falha ao completar a idempotência dentro da tx2 (que aplica o
        // resultado do PSP e grava o evento): a transação inteira desfaz.
        Mockito.doThrow(new IllegalStateException("simulated tx2 failure"))
                .when(idempotencyStore)
                .complete(Mockito.any(), Mockito.anyInt(), Mockito.any());

        try {
            TestHttpClient.Response created = api.post(
                    "/v1/payments",
                    paymentBody(1_000, "tok_outbox_rollback"),
                    idempotentHeaders(merchant.apiKey(), "outbox-rollback"));
            assertThat(created.status()).as(created.body()).isEqualTo(500);
        } finally {
            Mockito.doCallRealMethod()
                    .when(idempotencyStore)
                    .complete(Mockito.any(), Mockito.anyInt(), Mockito.any());
            Mockito.clearInvocations(idempotencyStore);
        }

        String paymentId = jdbcTemplate.queryForObject(
                "select id::text from payment where merchant_id = ? limit 1",
                String.class, merchant.id());

        // A tx1 commitou o PENDING; a tx2 desfeita não deixou transição
        // aplicada nem evento no outbox.
        String status = jdbcTemplate.queryForObject(
                "select status from payment where id = ?",
                String.class, UUID.fromString(paymentId));
        assertThat(status).isEqualTo("PENDING");
        assertThat(countEvents(paymentId, "payment.authorized")).isZero();
        assertThat(countAllEvents(paymentId)).isZero();
    }

    @Test
    void captureEmitsCapturedEvent() {
        CreatedMerchant merchant = createMerchant("Loja Outbox Captura");
        String paymentId = createAuthorized(merchant, "outbox-capture");

        TestHttpClient.Response captured = api.post(
                "/v1/payments/" + paymentId + "/capture",
                "{}",
                idempotentHeaders(merchant.apiKey(), "outbox-capture-op"));

        assertThat(captured.status()).as(captured.body()).isEqualTo(200);
        assertThat(captured.json().get("status").asText()).isEqualTo("CAPTURED");
        assertThat(countEvents(paymentId, "payment.captured")).isEqualTo(1);
    }

    @Test
    void cancelUnknownReconcileRegistersCanceledOnce() {
        CreatedMerchant merchant = createMerchant("Loja Outbox Cancel");
        String paymentId = createAuthorized(merchant, "outbox-cancel");

        // Cancelamento com resultado desconhecido: o PSP demora além do
        // read timeout, o pagamento segue AUTHORIZED com erro e nenhum
        // evento de cancelamento é gravado ainda.
        PSP.stubFor(post(urlPathMatching("/psp/v1/authorizations/[^/]+/cancellations"))
                .atPriority(1)
                .willReturn(json(200, authorizationBody("CANCELED", null))
                        .withFixedDelay(600)));

        TestHttpClient.Response cancel = api.post(
                "/v1/payments/" + paymentId + "/cancel",
                "{\"reason\":\"Cliente desistiu\"}",
                idempotentHeaders(merchant.apiKey(), "outbox-cancel-op"));

        assertThat(cancel.status()).as(cancel.body()).isEqualTo(202);
        assertThat(cancel.json().get("status").asText()).isEqualTo("AUTHORIZED");
        assertThat(cancel.json().get("last_psp_error").asText()).isEqualTo("psp_timeout");
        assertThat(countEvents(paymentId, "payment.canceled")).isZero();

        // A conciliação descobre o CANCELED no PSP e registra o evento uma
        // única vez; repetir a conciliação não duplica o evento.
        PSP.stubFor(get(urlPathMatching("/psp/v1/authorizations/by-reference/.*"))
                .atPriority(1)
                .willReturn(json(200, authorizationBody("CANCELED", null))));

        TestHttpClient.Response reconciled = api.post(
                "/v1/admin/payments/" + paymentId + "/reconcile",
                "{}",
                adminHeaders());
        assertThat(reconciled.status()).as(reconciled.body()).isEqualTo(200);
        assertThat(reconciled.json().get("reconciled").asBoolean()).isTrue();
        assertThat(reconciled.json().get("payment").get("status").asText())
                .isEqualTo("CANCELED");
        assertThat(countEvents(paymentId, "payment.canceled")).isEqualTo(1);

        TestHttpClient.Response again = api.post(
                "/v1/admin/payments/" + paymentId + "/reconcile",
                "{}",
                adminHeaders());
        assertThat(again.json().get("reconciled").asBoolean()).isFalse();
        assertThat(again.json().get("reason").asText()).isEqualTo("already_resolved");
        assertThat(countEvents(paymentId, "payment.canceled")).isEqualTo(1);
    }

    private String createAuthorized(CreatedMerchant merchant, String key) {
        TestHttpClient.Response created = api.post(
                "/v1/payments",
                paymentBody(1_000, "tok_outbox_authorized"),
                idempotentHeaders(merchant.apiKey(), key));
        assertThat(created.status()).as(created.body()).isEqualTo(201);
        assertThat(created.json().get("status").asText()).isEqualTo("AUTHORIZED");
        return created.json().get("id").asText();
    }

    private int countEvents(String paymentId, String eventType) {
        Integer count = jdbcTemplate.queryForObject(
                "select count(*) from outbox_event "
                        + "where aggregate_id = ? and event_type = ?",
                Integer.class, UUID.fromString(paymentId), eventType);
        return count == null ? 0 : count;
    }

    private int countAllEvents(String paymentId) {
        Integer count = jdbcTemplate.queryForObject(
                "select count(*) from outbox_event where aggregate_id = ?",
                Integer.class, UUID.fromString(paymentId));
        return count == null ? 0 : count;
    }
}
