package com.paysim.psp.domain;

import java.time.Instant;

import com.paysim.psp.api.AuthorizationResponse;

/**
 * Autorização registrada no simulador. Imutável: cada transição cria uma nova
 * instância.
 */
public record PspAuthorization(
        String pspReference,
        String reference,
        long amountCents,
        String currency,
        String paymentToken,
        PspStatus status,
        String declineCode,
        Instant createdAt,
        Instant updatedAt) {

    public PspAuthorization withStatus(PspStatus newStatus, Instant now) {
        return new PspAuthorization(
                pspReference, reference, amountCents, currency, paymentToken,
                newStatus, declineCode, createdAt, now);
    }

    public AuthorizationResponse toResponse() {
        return new AuthorizationResponse(
                pspReference,
                status.name(),
                amountCents,
                currency,
                reference,
                declineCode,
                createdAt,
                updatedAt);
    }
}
