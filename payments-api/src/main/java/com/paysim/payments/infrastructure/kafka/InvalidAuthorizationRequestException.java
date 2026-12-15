package com.paysim.payments.infrastructure.kafka;

/** Envelope inválido: não retentar o processamento, encaminhar diretamente à DLT. */
final class InvalidAuthorizationRequestException extends RuntimeException {

    InvalidAuthorizationRequestException(String message, Throwable cause) {
        super(message, cause);
    }

    InvalidAuthorizationRequestException(String message) {
        super(message);
    }
}
