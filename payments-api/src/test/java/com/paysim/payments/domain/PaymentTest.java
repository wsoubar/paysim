package com.paysim.payments.domain;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaymentTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    @Test
    void createsAlwaysPending() {
        Payment payment = Payment.create(
                UUID.randomUUID(),
                12_990,
                Currency.BRL,
                PaymentMethod.CARD,
                "tok_abc123",
                "Pedido 1",
                Map.of("order_id", "1"),
                NOW);

        assertThat(payment.getId()).isNotNull();
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(payment.getAmountCents()).isEqualTo(12_990);
        assertThat(payment.getCurrency()).isEqualTo(Currency.BRL);
        assertThat(payment.getMethod()).isEqualTo(PaymentMethod.CARD);
        assertThat(payment.getCreatedAt()).isEqualTo(NOW);
        assertThat(payment.getUpdatedAt()).isEqualTo(NOW);
        assertThat(payment.getMetadata()).containsEntry("order_id", "1");
    }

    @Test
    void metadataIsDefensivelyCopiedAndReadOnly() {
        Payment payment = Payment.create(
                UUID.randomUUID(), 100, Currency.BRL, PaymentMethod.CARD,
                "tok_abc123", null, new java.util.LinkedHashMap<>(Map.of("a", "b")), NOW);

        assertThatThrownBy(() -> payment.getMetadata().put("c", "d"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void acceptsNullMetadata() {
        Payment payment = Payment.create(
                UUID.randomUUID(), 100, Currency.BRL, PaymentMethod.CARD,
                "tok_abc123", null, null, NOW);

        assertThat(payment.getMetadata()).isNull();
    }
}
