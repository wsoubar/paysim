package com.paysim.merchants.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@Schema(description = "Dados para bootstrap de um comerciante.")
public record CreateMerchantRequest(
        @Schema(example = "Loja de exemplo")
        @NotBlank(message = "name must not be blank")
        @Size(max = 120, message = "name must have at most 120 characters")
        String name) {}
