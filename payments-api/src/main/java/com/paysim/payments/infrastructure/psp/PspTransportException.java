package com.paysim.payments.infrastructure.psp;

/**
 * Falha de transporte com o PSP.
 *
 * <p>{@code definitelyNotSent} indica que a requisição comprovadamente não
 * chegou ao PSP (connection refused/connect timeout). Quando falso, o PSP
 * pode ter processado a requisição (read timeout ou queda no meio).</p>
 */
class PspTransportException extends RuntimeException {

    private final boolean definitelyNotSent;
    private final String code;

    PspTransportException(
            String code, String message, boolean definitelyNotSent, Throwable cause) {
        super(message, cause);
        this.code = code;
        this.definitelyNotSent = definitelyNotSent;
    }

    String code() {
        return code;
    }

    boolean definitelyNotSent() {
        return definitelyNotSent;
    }
}
