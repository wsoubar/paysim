package com.paysim.webhooks;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;
import java.util.Base64;
import com.paysim.AbstractIntegrationTest;
import com.paysim.support.TestHttpClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

class WebhookDeliveryIntegrationTest extends AbstractIntegrationTest {
    private static final String ENCRYPTION_KEY=Base64.getEncoder().encodeToString(new byte[32]);
    @DynamicPropertySource static void webhookProperties(DynamicPropertyRegistry registry){registry.add("WEBHOOK_ENCRYPTION_KEY",()->ENCRYPTION_KEY);registry.add("paysim.webhooks.poll-delay",()->"PT1H");registry.add("paysim.webhooks.enabled",()->"false");registry.add("paysim.webhooks.kafka.enabled",()->"false");}
    @Autowired WebhookDeliveryRepository deliveries;
    @Autowired WebhookEndpointRepository endpoints;
    @Autowired WebhookDeliveryWorker worker;
    @Autowired WebhookEventListener listener;

    @Test void endpointIsScopedToMerchantAndGetNeverReturnsSecret() {
        var first=createMerchant("Webhook A");var second=createMerchant("Webhook B");
        TestHttpClient.Response created=api.post("/v1/webhook-endpoints","{\"url\":\"https://localhost/a\",\"events\":[\"payment.authorized\"]}",merchantHeaders(first.apiKey()));
        assertThat(created.status()).as(created.body()).isEqualTo(201);
        String secret=created.json().get("secret").asText();assertThat(secret).isNotBlank();
        var own=api.get("/v1/webhook-endpoints",merchantHeaders(first.apiKey()));
        var other=api.get("/v1/webhook-endpoints",merchantHeaders(second.apiKey()));
        assertThat(own.status()).isEqualTo(200);assertThat(own.body()).doesNotContain(secret).contains(created.json().get("id").asText());
        assertThat(other.status()).isEqualTo(200);assertThat(other.body()).doesNotContain(created.json().get("id").asText());
        assertThat(jdbcTemplate.queryForObject("select secret_ciphertext <> convert_to(?, 'UTF8') from webhook_endpoint where id=?",Boolean.class,secret,java.util.UUID.fromString(created.json().get("id").asText()))).isTrue();
    }

    @Test void rejectsRemoteHostInTestProfile() {
        var merchant=createMerchant("Webhook URL bloqueada");
        TestHttpClient.Response response=api.post("/v1/webhook-endpoints",
                "{\"url\":\"https://example.com/hook\",\"events\":[\"payment.authorized\"]}",
                merchantHeaders(merchant.apiKey()));
        assertThat(response.status()).as(response.body()).isEqualTo(400);
        assertThat(response.json().get("code").asText()).isEqualTo("invalid_webhook_url");
    }

    @Test void sendsPersistedDeliveryWithTimestampedHmacAndRetriesFailures() throws Exception {
        var merchant=createMerchant("Webhook entrega");
        var endpoint=api.post("/v1/webhook-endpoints",("{\"url\":\"http://localhost:%d/hooks/receipt\",\"events\":[\"payment.authorized\"]}").formatted(PSP.port()),merchantHeaders(merchant.apiKey()));
        assertThat(endpoint.status()).as(endpoint.body()).isEqualTo(201);
        java.util.UUID eventId=java.util.UUID.randomUUID();String raw=("{\"event_id\":\"%s\",\"event_type\":\"payment.authorized\",\"occurred_at\":\"2026-12-15T12:00:00Z\",\"schema_version\":1,\"data\":{\"merchant_id\":\"%s\",\"payment_id\":\"%s\"}}").formatted(eventId,merchant.id(),java.util.UUID.randomUUID());
        listener.receive(raw);
        PSP.stubFor(post(urlEqualTo("/hooks/receipt")).willReturn(aResponse().withStatus(503)));
        worker.poll();
        var deliveryId=jdbcTemplate.queryForObject("select id from webhook_delivery where event_id=?",Long.class,eventId);
        assertThat(jdbcTemplate.queryForObject("select attempts from webhook_delivery where id=?",Integer.class,deliveryId)).isEqualTo(1);
        jdbcTemplate.update("update webhook_delivery set next_attempt_at=now() where id=?",deliveryId);
        PSP.stubFor(post(urlEqualTo("/hooks/receipt")).willReturn(aResponse().withStatus(204)));
        worker.poll();
        assertThat(jdbcTemplate.queryForObject("select delivered_at is not null from webhook_delivery where id=?",Boolean.class,deliveryId)).isTrue();
        var request=PSP.getAllServeEvents().stream().filter(e->e.getRequest().getUrl().equals("/hooks/receipt")).reduce((a,b)->b).orElseThrow().getRequest();
        String timestamp=request.getHeader("X-Webhook-Timestamp");String signature=request.getHeader("X-Webhook-Signature");
        var saved=endpoints.findById(java.util.UUID.fromString(endpoint.json().get("id").asText())).orElseThrow();
        String secret=new WebhookSecretCipher(ENCRYPTION_KEY).decrypt(saved.getSecretNonce(),saved.getSecretCiphertext());
        javax.crypto.Mac mac=javax.crypto.Mac.getInstance("HmacSHA256");mac.init(new javax.crypto.spec.SecretKeySpec(secret.getBytes(java.nio.charset.StandardCharsets.UTF_8),"HmacSHA256"));
        String expected="v1="+java.util.HexFormat.of().formatHex(mac.doFinal((timestamp+"."+request.getBodyAsString()).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertThat(signature).isEqualTo(expected);assertThat(request.getHeader("X-Webhook-Id")).isEqualTo(eventId.toString());
    }
}
