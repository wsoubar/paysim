package com.paysim.payments.infrastructure.psp;

/**
 * Resposta inválida ou inesperada do PSP. Tratada como resultado desconhecido:
 * o PSP pode ter processado a operação antes de responder algo inválido.
 */
class PspProtocolException extends RuntimeException {

    PspProtocolException(String message) {
        super(message);
    }

    PspProtocolException(String message, Throwable cause) {
        super(message, cause);
    }
}
