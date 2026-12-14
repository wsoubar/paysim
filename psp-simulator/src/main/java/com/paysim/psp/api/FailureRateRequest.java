package com.paysim.psp.api;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;

public record FailureRateRequest(
        @DecimalMin(value = "0.0", message = "error_rate must be between 0 and 1")
        @DecimalMax(value = "1.0", message = "error_rate must be between 0 and 1")
        double errorRate) {
}
