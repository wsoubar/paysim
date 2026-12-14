package com.paysim.psp.api;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;

public record LatencyRequest(
        @Min(value = 0, message = "latency_ms must be zero or positive")
        long latencyMs) {
}
