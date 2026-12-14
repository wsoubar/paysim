package com.paysim.payments.domain;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Estados oficiais do pagamento e transições permitidas na Fase 1.
 *
 * <pre>
 * PENDING    -&gt; AUTHORIZED | DECLINED | FAILED | CANCELED
 * AUTHORIZED -&gt; CAPTURED | CANCELED
 * CAPTURED   -&gt; SETTLED | REFUNDED
 * </pre>
 *
 * <p>{@code SETTLED}, {@code DECLINED}, {@code FAILED}, {@code REFUNDED} e
 * {@code CANCELED} são terminais nesta fase. Estornos após a liquidação serão
 * tratados quando o módulo de refunds entrar (Fase 4), com nova decisão
 * registrada em ADR.</p>
 */
public enum PaymentStatus {
    PENDING,
    AUTHORIZED,
    CAPTURED,
    SETTLED,
    DECLINED,
    FAILED,
    REFUNDED,
    CANCELED;

    private static final Map<PaymentStatus, Set<PaymentStatus>> ALLOWED;

    static {
        Map<PaymentStatus, Set<PaymentStatus>> allowed = new EnumMap<>(PaymentStatus.class);
        for (PaymentStatus status : values()) {
            allowed.put(status, EnumSet.noneOf(PaymentStatus.class));
        }
        allowed.get(PENDING).addAll(
                EnumSet.of(AUTHORIZED, DECLINED, FAILED, CANCELED));
        allowed.get(AUTHORIZED).addAll(EnumSet.of(CAPTURED, CANCELED));
        allowed.get(CAPTURED).addAll(EnumSet.of(SETTLED, REFUNDED));
        ALLOWED = Collections.unmodifiableMap(allowed);
    }

    public boolean canTransitionTo(PaymentStatus target) {
        return target != null && ALLOWED.get(this).contains(target);
    }

    public boolean isTerminal() {
        return ALLOWED.get(this).isEmpty();
    }

    public Set<PaymentStatus> allowedTransitions() {
        return Collections.unmodifiableSet(ALLOWED.get(this));
    }
}
