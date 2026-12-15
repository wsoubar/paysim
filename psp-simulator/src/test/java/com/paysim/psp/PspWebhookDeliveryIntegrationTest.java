package com.paysim.psp;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.paysim.psp.application.PspSimulatorService;
import com.paysim.psp.support.PspTestClient;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "psp.webhook-delay-seconds=1")
class PspWebhookDeliveryIntegrationTest {
    private static final String SECRET = "sim-test-secret";
    private static final CopyOnWriteArrayList<Received> RECEIVED = new CopyOnWriteArrayList<>();
    private static final HttpServer TARGET = startTarget();

    @Autowired private PspSimulatorService service;
    @org.springframework.boot.test.web.server.LocalServerPort private int port;
    private PspTestClient client;

    @DynamicPropertySource
    static void webhookProperties(DynamicPropertyRegistry registry) {
        registry.add("psp.webhook-url", () -> "http://localhost:" + TARGET.getAddress().getPort() + "/hook");
        registry.add("psp.webhook-secret", () -> SECRET);
    }

    @BeforeEach
    void setup() {
        service.reset();
        service.updateLatency(0);
        RECEIVED.clear();
        client = new PspTestClient(port);
    }

    @Test
    void delayedScenarioSendsSignedWebhookAfterDelay() throws Exception {
        long started = System.nanoTime();
        client.post("/psp/v1/authorizations", authorization(UUID.randomUUID(), "tok_delayed_webhook"),
                Map.of("Idempotency-Key", "delay-webhook"));
        long elapsedMillis = (System.nanoTime() - started) / 1_000_000;
        assertThat(elapsedMillis).isLessThan(900);
        awaitDeliveries(1);
        assertThat(RECEIVED).hasSize(1);
        assertSigned(RECEIVED.getFirst());
    }

    @Test
    void duplicateScenarioResendsIdenticalSignedRequest() throws Exception {
        client.post("/psp/v1/authorizations", authorization(UUID.randomUUID(), "tok_duplicate_webhook"),
                Map.of("Idempotency-Key", "duplicate-webhook"));
        awaitDeliveries(2);
        assertThat(RECEIVED).hasSize(2);
        assertThat(RECEIVED.get(0)).isEqualTo(RECEIVED.get(1));
        assertSigned(RECEIVED.getFirst());
    }

    private static String authorization(UUID paymentId, String token) {
        return "{\"amount_cents\":1000,\"currency\":\"BRL\",\"payment_token\":\"" + token
                + "\",\"reference\":\"" + paymentId + "\",\"description\":null}";
    }

    private static HttpServer startTarget() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.createContext("/hook", exchange -> {
                byte[] body = exchange.getRequestBody().readAllBytes();
                RECEIVED.add(new Received(body, exchange.getRequestHeaders().getFirst("X-PSP-Timestamp"),
                        exchange.getRequestHeaders().getFirst("X-PSP-Signature")));
                exchange.sendResponseHeaders(200, -1);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    private static void assertSigned(Received received) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String actual = "v1=" + HexFormat.of().formatHex(mac.doFinal(concat(
                (received.timestamp() + ".").getBytes(StandardCharsets.UTF_8), received.body())));
        assertThat(received.signature()).isEqualTo(actual);
        assertThat(received.signature()).startsWith("v1=");
        assertThat(new String(received.body(), StandardCharsets.UTF_8)).contains("payment.authorized");
    }

    private static void awaitDeliveries(int count) throws InterruptedException {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
        while (RECEIVED.size() < count && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] all = java.util.Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, all, a.length, b.length);
        return all;
    }

    private record Received(byte[] body, String timestamp, String signature) {
        @Override public boolean equals(Object other) {
            return other instanceof Received received
                    && java.util.Arrays.equals(body, received.body)
                    && timestamp.equals(received.timestamp) && signature.equals(received.signature);
        }
        @Override public int hashCode() { return java.util.Arrays.hashCode(body); }
    }
}
