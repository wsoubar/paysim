package com.paysim.payments;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import com.paysim.AbstractIntegrationTest;
import com.paysim.payments.application.PaymentApplicationService;
import com.paysim.payments.application.PaymentEventRecorder;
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
}
