package com.paysim.payments.web;

import java.util.UUID;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.paysim.payments.api.ReconcileResponse;
import com.paysim.payments.application.PaymentApplicationService;

/**
 * Comandos administrativos de pagamento.
 */
@RestController
@RequestMapping("/v1/admin/payments")
@Tag(name = "Payments (admin)")
@SecurityRequirement(name = "adminApiKey")
public class PaymentAdminController {

    private final PaymentApplicationService paymentService;

    public PaymentAdminController(PaymentApplicationService paymentService) {
        this.paymentService = paymentService;
    }

    @PostMapping("/{id}/reconcile")
    @Operation(
            summary = "Concilia um pagamento com o PSP",
            description = """
                    Consulta o PSP pela referência externa (o id do pagamento) e aplica
                    o estado encontrado. É idempotente: se o pagamento já estiver
                    resolvido, devolve o estado atual com `reconciled=false`. Não cria
                    uma nova autorização.
                    """)
    @ApiResponse(responseCode = "200", description = "Pagamento após a conciliação",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = ReconcileResponse.class)))
    @ApiResponse(responseCode = "404", description = "Pagamento não encontrado")
    public ReconcileResponse reconcile(@PathVariable UUID id) {
        return paymentService.reconcile(id);
    }
}
