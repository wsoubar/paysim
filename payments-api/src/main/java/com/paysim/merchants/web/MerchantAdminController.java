package com.paysim.merchants.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.paysim.merchants.api.CreateMerchantRequest;
import com.paysim.merchants.api.CreateMerchantResponse;
import com.paysim.merchants.application.MerchantService;

/**
 * Bootstrap de comerciantes. Rota operacional, não exposta ao comerciante.
 */
@RestController
@RequestMapping("/v1/admin/merchants")
@Tag(name = "Merchants (admin)")
@SecurityRequirement(name = "adminApiKey")
public class MerchantAdminController {

    private final MerchantService merchantService;

    public MerchantAdminController(MerchantService merchantService) {
        this.merchantService = merchantService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(
            summary = "Cria um comerciante e devolve a API key uma única vez",
            description = "Protegido pela chave de admin configurada em PAYSIM_ADMIN_API_KEY.")
    @ApiResponse(responseCode = "201", description = "Comerciante criado")
    @ApiResponse(responseCode = "400", description = "Nome inválido")
    @ApiResponse(responseCode = "401", description = "Chave de admin ausente ou inválida")
    public CreateMerchantResponse create(@Valid @RequestBody CreateMerchantRequest request) {
        MerchantService.CreatedMerchant created = merchantService.create(request.name());
        return new CreateMerchantResponse(
                created.id(),
                created.name(),
                created.active(),
                created.createdAt(),
                created.apiKey());
    }
}
