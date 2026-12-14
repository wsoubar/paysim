package com.paysim.psp.api;

import jakarta.validation.constraints.Min;

public record TimeoutDelayRequest(
        @Min(value = 0, message = "timeout_delay_ms must be zero or positive")
        long timeoutDelayMs) {
}
