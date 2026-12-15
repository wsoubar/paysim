package com.paysim.psp.application;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.paysim.psp.api.SimulatorConfigResponse;

/**
 * Configuração mutável do simulador, exposta em {@code /sim/admin}.
 */
@Component
public class SimulatorSettings {

    private final AtomicLong latencyMs;
    private final AtomicLong timeoutDelayMs;
    private final AtomicInteger intermittentFailures;
    private volatile double errorRate;
    private final String webhookUrl;
    private final String webhookSecret;
    private final long webhookDelaySeconds;

    public SimulatorSettings(
            @Value("${psp.latency-ms:0}") long latencyMs,
            @Value("${psp.error-rate:0.0}") double errorRate,
            @Value("${psp.timeout-delay-ms:3000}") long timeoutDelayMs,
            @Value("${psp.intermittent-failures:2}") int intermittentFailures,
            @Value("${psp.webhook-url:}") String webhookUrl,
            @Value("${psp.webhook-secret:}") String webhookSecret,
            @Value("${psp.webhook-delay-seconds:2}") long webhookDelaySeconds) {
        this.latencyMs = new AtomicLong(latencyMs);
        this.errorRate = errorRate;
        this.timeoutDelayMs = new AtomicLong(timeoutDelayMs);
        this.intermittentFailures = new AtomicInteger(intermittentFailures);
        this.webhookUrl = webhookUrl;
        this.webhookSecret = webhookSecret;
        this.webhookDelaySeconds = webhookDelaySeconds;
    }

    public long latencyMs() {
        return latencyMs.get();
    }

    public void latencyMs(long value) {
        latencyMs.set(value);
    }

    public double errorRate() {
        return errorRate;
    }

    public void errorRate(double value) {
        errorRate = value;
    }

    public long timeoutDelayMs() {
        return timeoutDelayMs.get();
    }

    public void timeoutDelayMs(long value) {
        timeoutDelayMs.set(value);
    }

    public int intermittentFailures() {
        return intermittentFailures.get();
    }

    public String webhookUrl() { return webhookUrl; }
    public String webhookSecret() { return webhookSecret; }
    public long webhookDelaySeconds() { return webhookDelaySeconds; }

    public void intermittentFailures(int value) {
        intermittentFailures.set(value);
    }

    public SimulatorConfigResponse snapshot() {
        return new SimulatorConfigResponse(
                latencyMs(), errorRate(), timeoutDelayMs(), intermittentFailures());
    }
}
