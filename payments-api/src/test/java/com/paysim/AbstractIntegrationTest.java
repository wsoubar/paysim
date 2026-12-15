package com.paysim;

import java.util.Map;
import java.util.UUID;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.paysim.support.TestHttpClient;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Base para testes de integração que precisam de um PostgreSQL real, da
 * aplicação HTTP em uma porta aleatória e de um PSP controlável.
 *
 * <p>O container é iniciado uma única vez por JVM de testes e compartilhado
 * entre as classes. O PSP é um WireMock compartilhado: cada teste parte de
 * stubs padrão (autorização aprovada, captura e cancelamento aceitos) e pode
 * adicionar stubs específicos com prioridade maior.</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
public abstract class AbstractIntegrationTest {

    protected static final String ADMIN_API_KEY = "test-admin-key";
    protected static final String DEFAULT_PSP_REFERENCE = "psp_test_auth";

    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer("postgres:18-alpine")
                    .withDatabaseName("pag_test")
                    .withUsername("pag")
                    .withPassword("pag");

    protected static final WireMockServer PSP =
            new WireMockServer(WireMockConfiguration.options().dynamicPort());

    static {
        POSTGRES.start();
        PSP.start();
    }

    @LocalServerPort
    protected int port;

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    @Autowired
    private com.paysim.payments.application.PaymentApplicationService paymentService;

    protected TestHttpClient api;

    @DynamicPropertySource
    static void datasourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("paysim.psp.base-url", PSP::baseUrl);
    }

    @BeforeEach
    void initializeHttpClient() {
        PSP.resetAll();
        PSP.stubFor(post(urlEqualTo("/psp/v1/authorizations"))
                .atPriority(10)
                .willReturn(json(201, authorizationBody("AUTHORIZED", null))));
        PSP.stubFor(post(urlPathMatching("/psp/v1/authorizations/[^/]+/captures"))
                .atPriority(10)
                .willReturn(json(200, authorizationBody("CAPTURED", null))));
        PSP.stubFor(post(urlPathMatching("/psp/v1/authorizations/[^/]+/cancellations"))
                .atPriority(10)
                .willReturn(json(200, authorizationBody("CANCELED", null))));
        PSP.stubFor(get(urlPathMatching("/psp/v1/authorizations/by-reference/.*"))
                .atPriority(10)
                .willReturn(aResponse().withStatus(404)));
        api = new TestHttpClient(port);
    }

    protected static String authorizationBody(String status, String declineCode) {
        String decline = declineCode == null
                ? ""
                : ",\"decline_code\":\"" + declineCode + "\"";
        return """
                {"psp_reference":"%s","status":"%s","amount_cents":1000,
                 "currency":"BRL","reference":"payment-test"%s}
                """.formatted(DEFAULT_PSP_REFERENCE, status, decline);
    }

    protected static com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder json(
            int status, String body) {
        return aResponse()
                .withStatus(status)
                .withHeader("Content-Type", "application/json")
                .withBody(body);
    }

    protected CreatedMerchant createMerchant(String name) {
        String body = "{\"name\":\"" + name + "\"}";
        TestHttpClient.Response response = api.post(
                "/v1/admin/merchants",
                body,
                Map.of("Authorization", "Bearer " + ADMIN_API_KEY));

        assertThat(response.status()).as(response.body()).isEqualTo(201);
        UUID id = UUID.fromString(response.json().get("id").asText());
        String apiKey = response.json().get("api_key").asText();
        return new CreatedMerchant(id, apiKey);
    }

    protected void authorizePayment(TestHttpClient.Response created) {
        assertThat(created.status()).as(created.body()).isEqualTo(202);
        paymentService.authorizePending(UUID.fromString(created.json().get("id").asText()));
    }

    protected static String bearer(String apiKey) {
        return "Bearer " + apiKey;
    }

    protected static Map<String, String> merchantHeaders(String apiKey) {
        return Map.of("Authorization", bearer(apiKey));
    }

    protected static Map<String, String> idempotentHeaders(String apiKey, String idempotencyKey) {
        return Map.of(
                "Authorization", bearer(apiKey),
                "Idempotency-Key", idempotencyKey);
    }

    protected static Map<String, String> adminHeaders() {
        return Map.of("Authorization", "Bearer " + ADMIN_API_KEY);
    }

    protected static String paymentBody(long amountCents, String paymentToken) {
        return """
                {
                  "amount_cents": %d,
                  "currency": "BRL",
                  "method": "CARD",
                  "payment_token": "%s",
                  "description": "Pedido de teste",
                  "metadata": {"order_id": "test-1"}
                }
                """.formatted(amountCents, paymentToken);
    }

    protected record CreatedMerchant(UUID id, String apiKey) {}
}
