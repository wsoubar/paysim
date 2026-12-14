package com.paysim.payments.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Schema(description = "Comando administrativo de transição de estado (simulação da Fase 1).")
public record TransitionRequest(
        @Schema(description = "Estado de destino.", example = "AUTHORIZED")
        @NotBlank(message = "status is required")
        String status,

        @Schema(description = "Motivo registrado no histórico.", example = "simulated approval")
        @Size(max = 255, message = "reason must have at most 255 characters")
        String reason) {}
