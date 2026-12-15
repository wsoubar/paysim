package com.paysim.payments.web;

import java.net.URI;
import java.time.Instant;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.paysim.merchants.api.MerchantPrincipal;
import com.paysim.payments.api.CancelPaymentRequest;
import com.paysim.payments.api.CreatePaymentRequest;
import com.paysim.payments.api.PaymentResponse;
import com.paysim.payments.application.IdempotentResponse;
import com.paysim.payments.application.PaymentApplicationService;
import com.paysim.payments.domain.PaymentStatus;
import com.paysim.shared.error.ApiException;
import com.paysim.shared.web.PageResponse;

/**
 * API pública de pagamentos, sempre no escopo do comerciante autenticado.
 */
@RestController
@RequestMapping("/v1/payments")
@Tag(name = "Payments")
@SecurityRequirement(name = "merchantApiKey")
public class PaymentController {

    private final PaymentApplicationService paymentService;
    private final int defaultPageSize;
    private final int maxPageSize;

    public PaymentController(
            PaymentApplicationService paymentService,
            @Value("${paysim.payments.default-page-size:20}") int defaultPageSize,
            @Value("${paysim.payments.max-page-size:100}") int maxPageSize) {
        this.paymentService = paymentService;
        this.defaultPageSize = defaultPageSize;
        this.maxPageSize = maxPageSize;
    }

    @PostMapping
    @Operation(
            summary = "Aceita um pagamento para autorização assíncrona",
            description = """
                    Exige o header Idempotency-Key. Mesma chave + mesmo corpo devolve a
                    resposta original com Idempotent-Replayed: true; mesma chave + corpo
                    diferente devolve 422 idempotency_conflict. Um novo pagamento
                    responde 202 com o estado PENDING e o header Location para consulta.
                    A autorização no PSP é processada de forma assíncrona.
                    """)
    @Parameter(name = "Idempotency-Key", in = ParameterIn.HEADER, required = true,
            description = "Chave de idempotência, 1-255 caracteres [A-Za-z0-9._:-].")
    @ApiResponse(responseCode = "202", description = "Pagamento aceito ou replay idempotente",
            headers = @io.swagger.v3.oas.annotations.headers.Header(name = "Location",
                    description = "Caminho para consultar o pagamento"),
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = PaymentResponse.class,
                            description = "Na aceitação inicial, status é PENDING.")))
    @ApiResponse(responseCode = "201", description = "Replay de pagamento criado antes da autorização assíncrona",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = PaymentResponse.class)))
    @ApiResponse(responseCode = "400", description = "Requisição inválida")
    @ApiResponse(responseCode = "401", description = "API key ausente ou inválida")
    @ApiResponse(responseCode = "422", description = "Conflito de idempotência")
    public ResponseEntity<String> create(
            @RequestAttribute(MerchantPrincipal.REQUEST_ATTRIBUTE) MerchantPrincipal principal,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody CreatePaymentRequest request) {

        IdempotentResponse result =
                paymentService.create(principal.merchantId(), idempotencyKey, request);

        return respond(result, true);
    }

    @PostMapping("/{id}/capture")
    @Operation(
            summary = "Captura um pagamento autorizado",
            description = """
                    Exige Idempotency-Key. Só um pagamento AUTHORIZED pode ser capturado.
                    Rejeição definitiva do PSP devolve 422 psp_rejected; resultado
                    desconhecido devolve 202 com o estado atual para conciliação.
                    """)
    @Parameter(name = "Idempotency-Key", in = ParameterIn.HEADER, required = true,
            description = "Chave de idempotência, 1-255 caracteres [A-Za-z0-9._:-].")
    @ApiResponse(responseCode = "200", description = "Pagamento capturado ou replay idempotente",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = PaymentResponse.class)))
    @ApiResponse(responseCode = "202", description = "Resultado desconhecido; pagamento aguardando conciliação")
    @ApiResponse(responseCode = "409", description = "Transição local inválida")
    @ApiResponse(responseCode = "422", description = "Captura rejeitada pelo PSP")
    @ApiResponse(responseCode = "503", description = "PSP indisponível; captura não enviada")
    public ResponseEntity<String> capture(
            @RequestAttribute(MerchantPrincipal.REQUEST_ATTRIBUTE) MerchantPrincipal principal,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @PathVariable java.util.UUID id) {

        return respond(
                paymentService.capture(principal.merchantId(), id, idempotencyKey), false);
    }

    @PostMapping("/{id}/cancel")
    @Operation(
            summary = "Cancela um pagamento PENDING ou AUTHORIZED",
            description = """
                    Exige Idempotency-Key. Um pagamento PENDING sem referência no PSP
                    ainda pode estar com autorização em voo; nesse caso responde 409
                    authorization_in_progress e permite repetir a chave após a resolução.
                    Pagamentos com referência têm o cancelamento enviado ao PSP.
                    Rejeição definitiva do PSP devolve 422 psp_rejected; resultado
                    desconhecido devolve 202 com o estado atual.
                    """)
    @Parameter(name = "Idempotency-Key", in = ParameterIn.HEADER, required = true,
            description = "Chave de idempotência, 1-255 caracteres [A-Za-z0-9._:-].")
    @ApiResponse(responseCode = "200", description = "Pagamento cancelado ou replay idempotente",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = PaymentResponse.class)))
    @ApiResponse(responseCode = "202", description = "Resultado desconhecido; pagamento aguardando conciliação")
    @ApiResponse(responseCode = "409", description = "Autorização pendente ou transição local inválida")
    @ApiResponse(responseCode = "422", description = "Cancelamento rejeitado pelo PSP")
    @ApiResponse(responseCode = "503", description = "PSP indisponível; cancelamento não enviado")
    public ResponseEntity<String> cancel(
            @RequestAttribute(MerchantPrincipal.REQUEST_ATTRIBUTE) MerchantPrincipal principal,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @PathVariable java.util.UUID id,
            @RequestBody(required = false) @Valid CancelPaymentRequest request) {

        return respond(
                paymentService.cancel(principal.merchantId(), id, idempotencyKey, request),
                false);
    }

    @GetMapping("/{id}")
    @Operation(summary = "Consulta um pagamento do comerciante autenticado")
    @ApiResponse(responseCode = "200", description = "Pagamento encontrado",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(implementation = PaymentResponse.class)))
    @ApiResponse(responseCode = "404", description = "Pagamento não encontrado")
    public PaymentResponse get(
            @RequestAttribute(MerchantPrincipal.REQUEST_ATTRIBUTE) MerchantPrincipal principal,
            @PathVariable java.util.UUID id) {
        return paymentService.get(principal.merchantId(), id);
    }

    @GetMapping
    @Operation(
            summary = "Lista pagamentos do comerciante autenticado",
            description = """
                    Filtra por status e por intervalo de criação. `from` é inclusivo e
                    `to` é exclusivo; ambos em ISO-8601 UTC.
                    """)
    @ApiResponse(responseCode = "200", description = "Página de pagamentos")
    public PageResponse<PaymentResponse> list(
            @RequestAttribute(MerchantPrincipal.REQUEST_ATTRIBUTE) MerchantPrincipal principal,
            @RequestParam(required = false) PaymentStatus status,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {

        int resolvedPage = page == null ? 0 : page;
        int resolvedSize = size == null ? defaultPageSize : size;

        if (resolvedPage < 0) {
            throw ApiException.badRequest(
                    "invalid_pagination", "page must be greater than or equal to zero.");
        }
        if (resolvedSize < 1 || resolvedSize > maxPageSize) {
            throw ApiException.badRequest(
                    "invalid_pagination",
                    "size must be between 1 and " + maxPageSize + ".");
        }

        Page<PaymentResponse> result = paymentService.list(
                principal.merchantId(), status, from, to, resolvedPage, resolvedSize);

        return PageResponse.of(
                result.getContent(),
                result.getNumber(),
                result.getSize(),
                result.getTotalElements(),
                result.getTotalPages());
    }

    private static ResponseEntity<String> respond(
            IdempotentResponse result, boolean includeLocation) {
        ResponseEntity.BodyBuilder builder = ResponseEntity
                .status(result.status())
                .contentType(MediaType.APPLICATION_JSON);

        if (result.replayed()) {
            builder.header("Idempotent-Replayed", "true");
        }
        if (includeLocation && result.paymentId() != null
                && (!result.replayed() || result.status() == 202)) {
            builder.location(URI.create("/v1/payments/" + result.paymentId()));
        }

        return builder.body(result.body());
    }
}
