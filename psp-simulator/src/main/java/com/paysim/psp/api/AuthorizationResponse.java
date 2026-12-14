package com.paysim.psp.api;

import java.time.Instant;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Estado atual de uma autorização no PSP simulado.")
public record AuthorizationResponse(
        String pspReference,
        String status,
        long amountCents,
        String currency,
        String reference,
        String declineCode,
        Instant createdAt,
        Instant updatedAt) {
}
