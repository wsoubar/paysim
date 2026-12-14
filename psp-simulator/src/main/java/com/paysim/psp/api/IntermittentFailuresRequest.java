package com.paysim.psp.api;

import jakarta.validation.constraints.Min;

public record IntermittentFailuresRequest(
        @Min(value = 0, message = "failures must be zero or positive")
        int failures) {
}
