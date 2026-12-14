package com.paysim.payments.domain;

/**
 * Tentativa de transição proibida pela máquina de estados.
 *
 * <p>Exceção de domínio pura: não conhece HTTP. A borda a traduz para
 * {@code 409 invalid_transition}.</p>
 */
public class InvalidPaymentTransitionException extends RuntimeException {

    private final PaymentStatus from;
    private final PaymentStatus to;

    public InvalidPaymentTransitionException(PaymentStatus from, PaymentStatus to) {
        super("Transition from " + from + " to " + to + " is not allowed");
        this.from = from;
        this.to = to;
    }

    public PaymentStatus from() {
        return from;
    }

    public PaymentStatus to() {
        return to;
    }
}
