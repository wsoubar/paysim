package com.paysim.payments.web;

import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.paysim.payments.api.PaymentResponse;
import com.paysim.payments.api.TransitionRequest;
import com.paysim.payments.application.PaymentApplicationService;

/**
 * Comando administrativo de transição de estado.
 *
 * <p><strong>Simulação temporária da Fase 1.</strong> Este endpoint existe
 * apenas para exercitar a máquina de estados sem PSP. Na Fase 2 ele será
 * removido, pois os estados passarão a ser decididos pelo resultado do
 * {@code psp-simulator}.</p>
 */
@RestController
@RequestMapping("/v1/admin/payments")
@Tag(name = "Payments (admin — simulação Fase 1)")
@SecurityRequirement(name = "adminApiKey")
public class PaymentAdminController {

    private final PaymentApplicationService paymentService;

    public PaymentAdminController(PaymentApplicationService paymentService) {
        this.paymentService = paymentService;
    }

    @PostMapping("/{id}/transitions")
    @Operation(
            summary = "Aplica uma transição de estado (simulação da Fase 1)",
            description = """
                    Endpoint temporário e operacional. Não é exposto ao comerciante.
                    Será removido na Fase 2, quando o PSP decidir os estados.
                    """)
    @ApiResponse(responseCode = "200", description = "Transição aplicada",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = PaymentResponse.class)))
    @ApiResponse(responseCode = "404", description = "Pagamento não encontrado")
    @ApiResponse(responseCode = "409", description = "Transição inválida")
    public PaymentResponse transition(
            @PathVariable UUID id, @Valid @RequestBody TransitionRequest request) {
        return paymentService.transition(id, request.status(), request.reason());
    }
}
