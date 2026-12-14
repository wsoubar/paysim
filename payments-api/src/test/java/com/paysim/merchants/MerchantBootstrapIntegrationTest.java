package com.paysim.merchants;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.paysim.AbstractIntegrationTest;
import com.paysim.support.TestHttpClient;

import static org.assertj.core.api.Assertions.assertThat;

class MerchantBootstrapIntegrationTest extends AbstractIntegrationTest {

    @Test
    void createsMerchantAndStoresOnlyTheApiKeyHash() throws Exception {
        TestHttpClient.Response response = api.post(
                "/v1/admin/merchants",
                "{\"name\":\"Loja Hash\"}",
                adminHeaders());

        assertThat(response.status()).as(response.body()).isEqualTo(201);
        assertThat(response.json().get("name").asText()).isEqualTo("Loja Hash");
        assertThat(response.json().get("active").asBoolean()).isTrue();

        String apiKey = response.json().get("api_key").asText();
        assertThat(apiKey).startsWith("sk_sim_").hasSizeGreaterThan(40);

        String storedHash = jdbcTemplate.queryForObject(
                "select api_key_hash from merchant where id = ?",
                String.class,
                java.util.UUID.fromString(response.json().get("id").asText()));

        String expectedHash = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256")
                        .digest(apiKey.getBytes(StandardCharsets.UTF_8)));

        assertThat(storedHash).isEqualTo(expectedHash).isNotEqualTo(apiKey);
    }

    @Test
    void theReturnedKeyAuthenticatesTheMerchant() {
        CreatedMerchant merchant = createMerchant("Loja Autenticada");

        TestHttpClient.Response response = api.get(
                "/v1/payments", merchantHeaders(merchant.apiKey()));

        assertThat(response.status()).as(response.body()).isEqualTo(200);
        assertThat(response.json().get("items")).isEmpty();
    }

    @Test
    void rejectsMissingOrWrongAdminKey() {
        TestHttpClient.Response missing = api.post(
                "/v1/admin/merchants", "{\"name\":\"Sem chave\"}", Map.of());
        assertThat(missing.status()).isEqualTo(401);
        assertThat(missing.json().get("code").asText()).isEqualTo("unauthorized");
        assertThat(missing.header("WWW-Authenticate")).isEqualTo("Bearer");

        TestHttpClient.Response wrong = api.post(
                "/v1/admin/merchants",
                "{\"name\":\"Chave errada\"}",
                Map.of("Authorization", "Bearer not-the-admin-key"));
        assertThat(wrong.status()).isEqualTo(401);

        CreatedMerchant merchant = createMerchant("Comerciante não admin");
        TestHttpClient.Response merchantKey = api.post(
                "/v1/admin/merchants",
                "{\"name\":\"Com chave de merchant\"}",
                merchantHeaders(merchant.apiKey()));
        assertThat(merchantKey.status()).isEqualTo(401);
    }

    @Test
    void validatesTheMerchantName() {
        TestHttpClient.Response response = api.post(
                "/v1/admin/merchants", "{\"name\":\"   \"}", adminHeaders());

        assertThat(response.status()).isEqualTo(400);
        assertThat(response.json().get("code").asText()).isEqualTo("validation_error");
        assertThat(response.json().get("errors").get(0).get("field").asText()).isEqualTo("name");
    }
}
