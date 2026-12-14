package com.paysim.payments.domain;

import java.time.Instant;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaymentStatusTest {

    private static final Instant BASE = Instant.parse("2026-01-01T00:00:00Z");

    private static final Map<PaymentStatus, Set<PaymentStatus>> VALID = new EnumMap<>(Map.of(
            PaymentStatus.PENDING, EnumSet.of(
                    PaymentStatus.AUTHORIZED,
                    PaymentStatus.DECLINED,
                    PaymentStatus.FAILED,
                    PaymentStatus.CANCELED),
            PaymentStatus.AUTHORIZED, EnumSet.of(
                    PaymentStatus.CAPTURED,
                    PaymentStatus.CANCELED),
            PaymentStatus.CAPTURED, EnumSet.of(
                    PaymentStatus.SETTLED,
                    PaymentStatus.REFUNDED)));

    static Stream<Arguments> transitionMatrix() {
        return Stream.of(PaymentStatus.values())
                .flatMap(from -> Stream.of(PaymentStatus.values())
                        .map(to -> Arguments.of(
                                from,
                                to,
                                VALID.getOrDefault(from, Set.of()).contains(to))));
    }

    @ParameterizedTest(name = "{0} -> {1} (permitida={2})")
    @MethodSource("transitionMatrix")
    void validatesEveryTransitionInTheMatrix(
            PaymentStatus from, PaymentStatus to, boolean allowed) {
        Payment payment = paymentIn(from);

        if (allowed) {
            Instant transitionedAt = payment.getUpdatedAt().plusSeconds(1);
            payment.transitionTo(to, transitionedAt);

            assertThat(payment.getStatus()).isEqualTo(to);
            assertThat(payment.getUpdatedAt()).isEqualTo(transitionedAt);
        } else {
            Instant before = payment.getUpdatedAt();

            assertThatThrownBy(() -> payment.transitionTo(to, before.plusSeconds(1)))
                    .isInstanceOf(InvalidPaymentTransitionException.class)
                    .hasMessageContaining(from.name())
                    .hasMessageContaining(to.name());

            assertThat(payment.getStatus()).isEqualTo(from);
            assertThat(payment.getUpdatedAt()).isEqualTo(before);
        }
    }

    @Test
    void marksOnlyTheDocumentedTerminalStates() {
        assertThat(PaymentStatus.PENDING.isTerminal()).isFalse();
        assertThat(PaymentStatus.AUTHORIZED.isTerminal()).isFalse();
        assertThat(PaymentStatus.CAPTURED.isTerminal()).isFalse();

        assertThat(PaymentStatus.SETTLED.isTerminal()).isTrue();
        assertThat(PaymentStatus.DECLINED.isTerminal()).isTrue();
        assertThat(PaymentStatus.FAILED.isTerminal()).isTrue();
        assertThat(PaymentStatus.REFUNDED.isTerminal()).isTrue();
        assertThat(PaymentStatus.CANCELED.isTerminal()).isTrue();
    }

    @Test
    void exposesTheAllowedTargets() {
        assertThat(PaymentStatus.PENDING.allowedTransitions())
                .containsExactlyInAnyOrder(
                        PaymentStatus.AUTHORIZED,
                        PaymentStatus.DECLINED,
                        PaymentStatus.FAILED,
                        PaymentStatus.CANCELED);
        assertThat(PaymentStatus.AUTHORIZED.allowedTransitions())
                .containsExactlyInAnyOrder(PaymentStatus.CAPTURED, PaymentStatus.CANCELED);
        assertThat(PaymentStatus.CAPTURED.allowedTransitions())
                .containsExactlyInAnyOrder(PaymentStatus.SETTLED, PaymentStatus.REFUNDED);
        assertThat(PaymentStatus.SETTLED.allowedTransitions()).isEmpty();
    }

    @Test
    void rejectsNullTarget() {
        Payment payment = paymentIn(PaymentStatus.PENDING);

        assertThatThrownBy(() -> payment.transitionTo(null, BASE.plusSeconds(1)))
                .isInstanceOf(InvalidPaymentTransitionException.class);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PENDING);
    }

    private static Payment paymentIn(PaymentStatus status) {
        Payment payment = Payment.create(
                UUID.randomUUID(),
                1_000,
                Currency.BRL,
                PaymentMethod.CARD,
                "tok_abc123",
                null,
                null,
                BASE);

        switch (status) {
            case PENDING -> {
                // já está PENDING
            }
            case DECLINED, FAILED, CANCELED ->
                    payment.transitionTo(status, BASE.plusSeconds(1));
            case AUTHORIZED ->
                    payment.transitionTo(PaymentStatus.AUTHORIZED, BASE.plusSeconds(1));
            case CAPTURED -> {
                payment.transitionTo(PaymentStatus.AUTHORIZED, BASE.plusSeconds(1));
                payment.transitionTo(PaymentStatus.CAPTURED, BASE.plusSeconds(2));
            }
            case SETTLED -> {
                payment.transitionTo(PaymentStatus.AUTHORIZED, BASE.plusSeconds(1));
                payment.transitionTo(PaymentStatus.CAPTURED, BASE.plusSeconds(2));
                payment.transitionTo(PaymentStatus.SETTLED, BASE.plusSeconds(3));
            }
            case REFUNDED -> {
                payment.transitionTo(PaymentStatus.AUTHORIZED, BASE.plusSeconds(1));
                payment.transitionTo(PaymentStatus.CAPTURED, BASE.plusSeconds(2));
                payment.transitionTo(PaymentStatus.REFUNDED, BASE.plusSeconds(3));
            }
        }
        assertThat(payment.getStatus()).isEqualTo(status);
        return payment;
    }
}
