package com.paysim.payments.domain;

/**
 * Limites de negócio do pagamento na Fase 1.
 */
public final class PaymentLimits {

    /**
     * Valor máximo aceito: R$ 10.000.000,00 em centavos. O mesmo limite está
     * na constraint {@code ck_payment_amount_max} da migração V3.
     */
    public static final long MAX_AMOUNT_CENTS = 1_000_000_000L;

    private PaymentLimits() {}
}
