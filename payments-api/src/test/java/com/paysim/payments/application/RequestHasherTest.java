package com.paysim.payments.application;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.paysim.payments.api.CreatePaymentRequest;

import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

class RequestHasherTest {

    private final RequestHasher hasher = new RequestHasher(new ObjectMapper());

    @Test
    void isStableForTheSameSemanticPayload() {
        CreatePaymentRequest first = request(
                metadata("order_id", "1", "source", "checkout"));
        CreatePaymentRequest second = request(
                metadata("source", "checkout", "order_id", "1"));

        assertThat(hasher.hash("CREATE_PAYMENT", first))
                .isEqualTo(hasher.hash("CREATE_PAYMENT", second));
    }

    @Test
    void changesWhenAnyBusinessFieldChanges() {
        String base = hasher.hash("CREATE_PAYMENT", request(metadata("a", "b")));

        assertThat(base).isNotEqualTo(hasher.hash(
                "CREATE_PAYMENT",
                new CreatePaymentRequest(
                        12_991L, "BRL", "CARD", "tok_abc123", null, metadata("a", "b"))));
        assertThat(base).isNotEqualTo(hasher.hash(
                "CREATE_PAYMENT",
                new CreatePaymentRequest(
                        12_990L, "BRL", "CARD", "tok_other", null, metadata("a", "b"))));
        assertThat(base).isNotEqualTo(hasher.hash(
                "CREATE_PAYMENT",
                new CreatePaymentRequest(
                        12_990L, "BRL", "CARD", "tok_abc123", "outra", metadata("a", "b"))));
    }

    @Test
    void includesTheOperation() {
        CreatePaymentRequest request = request(metadata("a", "b"));

        assertThat(hasher.hash("CREATE_PAYMENT", request))
                .isNotEqualTo(hasher.hash("OTHER_OPERATION", request));
    }

    private static CreatePaymentRequest request(Map<String, Object> metadata) {
        return new CreatePaymentRequest(12_990L, "BRL", "CARD", "tok_abc123", null, metadata);
    }

    private static Map<String, Object> metadata(String... pairs) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            metadata.put(pairs[i], pairs[i + 1]);
        }
        return metadata;
    }
}
