package com.paysim.merchants.api;

import java.time.Instant;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Comerciante criado. A API key só é exibida nesta resposta.")
public record CreateMerchantResponse(
        UUID id,
        String name,
        boolean active,
        Instant createdAt,
        @Schema(
                description = "API key em texto puro. Guarde-a: ela não pode ser recuperada.",
                example = "sk_sim_exemploDeChaveSimulada")
        String apiKey) {}
