package com.paysim.psp.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.paysim.psp.api.AuthorizationRequest;
import com.paysim.psp.api.AuthorizationResponse;
import com.paysim.psp.api.CancellationRequest;
import com.paysim.psp.api.CaptureRequest;
import com.paysim.psp.application.PspSimulatorService;

@RestController
@RequestMapping("/psp/v1/authorizations")
@Tag(name = "PSP — Authorizations")
public class PspAuthorizationController {

    private final PspSimulatorService service;

    public PspAuthorizationController(PspSimulatorService service) {
        this.service = service;
    }

    @PostMapping
    @Operation(
            summary = "Autoriza uma cobrança",
            description = """
                    O header Idempotency-Key é obrigatório. A mesma chave com o
                    mesmo corpo devolve a resposta original sem autorizar de novo.
                    """)
    @Parameter(name = "Idempotency-Key", in = ParameterIn.HEADER, required = true)
    public ResponseEntity<AuthorizationResponse> authorize(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody AuthorizationRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(service.authorize(request, idempotencyKey));
    }

    @GetMapping("/{pspReference}")
    @Operation(summary = "Consulta uma autorização pelo identificador do PSP")
    public AuthorizationResponse findByPspReference(@PathVariable String pspReference) {
        return service.findByPspReference(pspReference);
    }

    @GetMapping("/by-reference/{reference}")
    @Operation(summary = "Consulta uma autorização pela referência externa")
    public AuthorizationResponse findByReference(@PathVariable String reference) {
        return service.findByReference(reference);
    }

    @PostMapping("/{pspReference}/captures")
    @Operation(
            summary = "Captura uma autorização",
            description = "Idempotente pelo header Idempotency-Key.")
    @Parameter(name = "Idempotency-Key", in = ParameterIn.HEADER, required = true)
    public AuthorizationResponse capture(
            @PathVariable String pspReference,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody(required = false) CaptureRequest request) {
        return service.capture(
                pspReference,
                request == null ? new CaptureRequest(null, null) : request,
                idempotencyKey);
    }

    @PostMapping("/{pspReference}/cancellations")
    @Operation(
            summary = "Cancela uma autorização",
            description = "Idempotente pelo header Idempotency-Key.")
    @Parameter(name = "Idempotency-Key", in = ParameterIn.HEADER, required = true)
    public AuthorizationResponse cancel(
            @PathVariable String pspReference,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody(required = false) CancellationRequest request) {
        return service.cancel(
                pspReference,
                request == null ? new CancellationRequest(null) : request,
                idempotencyKey);
    }
}
