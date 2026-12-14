package com.paysim.psp.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;

@Schema(description = "Pedido de cancelamento de uma autorização.")
public record CancellationRequest(
        @Schema(example = "cancelado pelo comerciante")
        @Size(max = 255, message = "reason must have at most 255 characters")
        String reason) {
}
