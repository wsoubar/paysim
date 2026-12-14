package com.paysim.payments.api;

import java.util.Map;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import com.paysim.payments.domain.PaymentLimits;

@Schema(description = "Requisição de criação de pagamento.")
public record CreatePaymentRequest(
        @Schema(description = "Valor em centavos.", example = "12990", minimum = "1",
                maximum = "1000000000")
        @NotNull(message = "amount_cents is required")
        @Min(value = 1, message = "amount_cents must be greater than zero")
        @Max(value = PaymentLimits.MAX_AMOUNT_CENTS,
                message = "amount_cents must be at most 1000000000")
        Long amountCents,

        @Schema(description = "Moeda. Apenas BRL na Fase 1.", example = "BRL")
        @NotBlank(message = "currency is required")
        @Pattern(regexp = "BRL", message = "currency must be BRL")
        String currency,

        @Schema(description = "Meio de pagamento. Apenas CARD na Fase 1.", example = "CARD")
        @NotBlank(message = "method is required")
        @Pattern(regexp = "CARD", message = "method must be CARD")
        String method,

        @Schema(description = "Token simulado do cartão. Nunca envie PAN/CVV.",
                example = "tok_sim_abc123")
        @NotBlank(message = "payment_token is required")
        @Pattern(
                regexp = "^tok_[A-Za-z0-9_]{3,60}$",
                message = "payment_token must match tok_ followed by 3-60 alphanumeric characters")
        String paymentToken,

        @Schema(example = "Pedido 1234")
        @Size(max = 255, message = "description must have at most 255 characters")
        String description,

        @Schema(description = "Metadados livres do comerciante.", example = "{\"order_id\":\"1234\"}")
        @Size(max = 50, message = "metadata must have at most 50 entries")
        Map<String, Object> metadata) {}
