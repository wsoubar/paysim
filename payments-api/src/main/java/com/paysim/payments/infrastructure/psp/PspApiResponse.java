package com.paysim.payments.infrastructure.psp;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

@JsonIgnoreProperties(ignoreUnknown = true)
record PspApiResponse(
        @JsonProperty("psp_reference") String pspReference,
        @JsonProperty("status") String status,
        @JsonProperty("amount_cents") Long amountCents,
        @JsonProperty("currency") String currency,
        @JsonProperty("reference") String reference,
        @JsonProperty("decline_code") String declineCode,
        @JsonProperty("created_at") Instant createdAt,
        @JsonProperty("updated_at") Instant updatedAt) {
}
