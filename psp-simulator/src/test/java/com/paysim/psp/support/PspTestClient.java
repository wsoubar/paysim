package com.paysim.psp.support;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

public final class PspTestClient {

    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(10);

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(DEFAULT_TIMEOUT)
            .build();
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final int port;

    public PspTestClient(int port) {
        this.port = port;
    }

    public Response get(String path) {
        return get(path, DEFAULT_TIMEOUT);
    }

    public Response get(String path, Duration timeout) {
        return send(HttpRequest.newBuilder(uri(path))
                .timeout(timeout)
                .GET()
                .build());
    }

    public Response post(String path, String body) {
        return post(path, body, Map.of(), DEFAULT_TIMEOUT);
    }

    public Response post(String path, String body, String idempotencyKey) {
        return post(path, body, Map.of("Idempotency-Key", idempotencyKey), DEFAULT_TIMEOUT);
    }

    public Response post(String path, String body, Map<String, String> headers) {
        return post(path, body, headers, DEFAULT_TIMEOUT);
    }

    public Response post(
            String path, String body, Map<String, String> headers, Duration timeout) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri(path))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body == null ? "" : body));
        headers.forEach(builder::header);
        return send(builder.build());
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    private Response send(HttpRequest request) {
        try {
            HttpResponse<String> response =
                    client.send(request, HttpResponse.BodyHandlers.ofString());
            return new Response(response.statusCode(), response.headers(), response.body());
        } catch (IOException ex) {
            throw new TestHttpException(ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new TestHttpException(ex);
        }
    }

    public record Response(int status, java.net.http.HttpHeaders headers, String body) {

        public String header(String name) {
            return headers.firstValue(name).orElse(null);
        }

        public JsonNode json() {
            return new ObjectMapper().readTree(body);
        }
    }

    public static final class TestHttpException extends RuntimeException {
        public TestHttpException(Throwable cause) {
            super(cause);
        }
    }
}
