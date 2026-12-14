package com.paysim.payments.infrastructure.psp;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "paysim.psp")
public record PspProperties(
        String baseUrl,
        Duration connectTimeout,
        Duration readTimeout,
        Duration idempotencyWait,
        Retry retry,
        CircuitBreaker circuitBreaker) {

    public record Retry(
            int maxAttempts,
            Duration initialBackoff,
            Duration maxBackoff,
            double jitter) {
    }

    public record CircuitBreaker(
            int slidingWindowSize,
            int minimumNumberOfCalls,
            float failureRateThreshold,
            Duration waitDurationInOpenState,
            int permittedNumberOfCallsInHalfOpenState) {
    }
}
