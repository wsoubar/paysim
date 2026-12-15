package com.paysim.psp.domain;

/**
 * Cenários mágicos do simulador, escolhidos por valor e/ou token.
 */
public enum Scenario {
    APPROVED,
    DECLINED,
    TIMEOUT,
    TIMEOUT_LOST,
    INTERMITTENT_ERROR,
    ERROR_500_ALWAYS,
    RESERVED_FOR_PHASE_3,
    DELAYED_WEBHOOK,
    DUPLICATE_WEBHOOK
}
