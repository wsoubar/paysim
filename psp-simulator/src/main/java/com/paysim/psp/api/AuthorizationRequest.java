package com.paysim.psp.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

@Schema(description = "Pedido de autorização enviado ao PSP simulado.")
public record AuthorizationRequest(
        @Schema(example = "1000")
        @Positive(message = "amount_cents must be greater than zero")
        long amountCents,

        @Schema(example = "BRL")
        @NotBlank(message = "currency is required")
        @Pattern(regexp = "BRL", message = "currency must be BRL")
        String currency,

        @Schema(example = "tok_approved")
        @NotBlank(message = "payment_token is required")
        @Pattern(regexp = "^tok_[A-Za-z0-9_]{3,60}$",
                message = "payment_token must match tok_ followed by 3-60 alphanumeric characters")
        String paymentToken,

        @Schema(description = "Referência externa do chamador; usada para consulta por referência.",
                example = "payment-uuid")
        @NotBlank(message = "reference is required")
        @Size(max = 120, message = "reference must have at most 120 characters")
        String reference,

        @Schema(example = "Pedido 1234")
        @Size(max = 255, message = "description must have at most 255 characters")
        String description) {
}
