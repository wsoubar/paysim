package com.paysim.psp.domain;

/**
 * Estados possíveis de uma autorização no PSP simulado.
 */
public enum PspStatus {
    AUTHORIZED,
    DECLINED,
    CAPTURED,
    CANCELED
}
