package com.paysim.psp.application;

/**
 * Erro de negócio ou de infraestrutura do simulador.
 */
public class SimulatorException extends RuntimeException {

    private final int status;
    private final String code;

    public SimulatorException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }
}
