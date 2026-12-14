package com.paysim.payments.infrastructure.psp;

/**
 * Resposta 4xx do PSP. Indica rejeição da requisição (não processada como
 * operação de negócio).
 */
class PspClientException extends RuntimeException {

    private final int status;
    private final String code;

    PspClientException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    int status() {
        return status;
    }

    String code() {
        return code;
    }
}
