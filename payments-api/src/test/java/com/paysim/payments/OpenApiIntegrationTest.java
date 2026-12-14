package com.paysim.payments;

import org.junit.jupiter.api.Test;

import com.paysim.AbstractIntegrationTest;
import com.paysim.support.TestHttpClient;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifica de fato que o springdoc funciona com Spring Boot 4.2 / Jackson 3,
 * tanto no documento OpenAPI quanto na Swagger UI.
 */
class OpenApiIntegrationTest extends AbstractIntegrationTest {

    @Test
    void exposesTheOpenApiDocument() {
        TestHttpClient.Response response = api.get("/v3/api-docs", java.util.Map.of());

        assertThat(response.status()).as(response.body()).isEqualTo(200);
        assertThat(response.body())
                .contains("\"/v1/payments\"")
                .contains("\"/v1/payments/{id}\"")
                .contains("\"/v1/admin/merchants\"")
                .contains("\"/v1/admin/payments/{id}/transitions\"")
                .contains("\"merchantApiKey\"")
                .contains("\"adminApiKey\"")
                .contains("\"PaymentResponse\"");
    }

    @Test
    void servesTheSwaggerUi() {
        TestHttpClient.Response redirect = api.get("/swagger-ui.html", java.util.Map.of());

        assertThat(redirect.status()).isIn(200, 302);
        if (redirect.status() == 302) {
            assertThat(redirect.header("Location")).contains("swagger-ui");
        }

        TestHttpClient.Response page = api.get("/swagger-ui/index.html", java.util.Map.of());
        assertThat(page.status()).as(page.body()).isEqualTo(200);
        assertThat(page.body()).containsIgnoringCase("swagger");
    }
}
