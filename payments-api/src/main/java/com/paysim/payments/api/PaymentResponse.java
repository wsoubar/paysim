package com.paysim.payments.api;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;

import com.paysim.payments.domain.Payment;

@Schema(description = "Representação pública de um pagamento.")
public record PaymentResponse(
        UUID id,
        UUID merchantId,
        long amountCents,
        String currency,
        String method,
        String paymentToken,
        String description,
        String status,
        @Schema(description = "Referência da autorização no PSP, quando existir.")
        String pspReference,
        @Schema(description = "Código de recusa devolvido pelo PSP, quando houver.")
        String declineCode,
        @Schema(description = "Último erro de integração com o PSP, quando houver.")
        String lastPspError,
        Map<String, Object> metadata,
        Instant createdAt,
        Instant updatedAt) {

    public static PaymentResponse from(Payment payment) {
        return new PaymentResponse(
                payment.getId(),
                payment.getMerchantId(),
                payment.getAmountCents(),
                payment.getCurrency().name(),
                payment.getMethod().name(),
                payment.getPaymentToken(),
                payment.getDescription(),
                payment.getStatus().name(),
                payment.getPspReference(),
                payment.getDeclineCode(),
                payment.getLastPspError(),
                payment.getMetadata(),
                payment.getCreatedAt(),
                payment.getUpdatedAt());
    }
}
