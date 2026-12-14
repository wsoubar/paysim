package com.paysim.payments.infrastructure.psp;

/**
 * Resposta 5xx do PSP. A requisição pode ter sido processada.
 */
class PspServerException extends RuntimeException {

    private final int status;

    PspServerException(int status, String message) {
        super(message);
        this.status = status;
    }

    int status() {
        return status;
    }
}
