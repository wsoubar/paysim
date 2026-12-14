package com.paysim.payments.infrastructure.psp;

import com.fasterxml.jackson.annotation.JsonProperty;

record PspAuthorizationApiRequest(
        @JsonProperty("amount_cents") long amountCents,
        @JsonProperty("currency") String currency,
        @JsonProperty("payment_token") String paymentToken,
        @JsonProperty("reference") String reference,
        @JsonProperty("description") String description) {
}
