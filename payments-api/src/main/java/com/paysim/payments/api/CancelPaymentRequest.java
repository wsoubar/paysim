package com.paysim.payments.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;

@Schema(description = "Motivo opcional do cancelamento solicitado pelo comerciante.")
public record CancelPaymentRequest(
        @Schema(example = "Cliente desistiu da compra")
        @Size(max = 255, message = "reason must have at most 255 characters")
        String reason) {
}
