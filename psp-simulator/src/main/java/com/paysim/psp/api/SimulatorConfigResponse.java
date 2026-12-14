package com.paysim.psp.api;

public record SimulatorConfigResponse(
        long latencyMs,
        double errorRate,
        long timeoutDelayMs,
        int intermittentFailures) {
}
