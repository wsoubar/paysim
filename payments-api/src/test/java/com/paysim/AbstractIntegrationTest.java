package com.paysim;

import java.util.Map;
import java.util.UUID;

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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Base para testes de integração que precisam de um PostgreSQL real e da
 * aplicação HTTP em uma porta aleatória.
 *
 * <p>O container é iniciado uma única vez por JVM de testes e compartilhado
 * entre as classes. As propriedades de conexão sobrescrevem o datasource do
 * perfil {@code test}.</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
public abstract class AbstractIntegrationTest {

    protected static final String ADMIN_API_KEY = "test-admin-key";

    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer("postgres:18-alpine")
                    .withDatabaseName("pag_test")
                    .withUsername("pag")
                    .withPassword("pag");

    static {
        POSTGRES.start();
    }

    @LocalServerPort
    protected int port;

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    protected TestHttpClient api;

    @DynamicPropertySource
    static void datasourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @BeforeEach
    void initializeHttpClient() {
        api = new TestHttpClient(port);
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
