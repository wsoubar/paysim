package com.paysim.psp.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

@Schema(description = "Pedido de captura. Sem amount_cents, captura o valor total.")
public record CaptureRequest(
        @Schema(example = "1000")
        @Positive(message = "amount_cents must be greater than zero")
        Long amountCents,

        @Schema(example = "captura solicitada pelo comerciante")
        @Size(max = 255, message = "reason must have at most 255 characters")
        String reason) {
}
