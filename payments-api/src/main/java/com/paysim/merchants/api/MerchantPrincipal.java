package com.paysim.merchants.api;

import java.util.UUID;

/**
 * Identidade autenticada de um comerciante, derivada da API key.
 */
public record MerchantPrincipal(UUID merchantId, String name) {

    /** Nome do atributo de requisição onde o principal autenticado é publicado. */
    public static final String REQUEST_ATTRIBUTE = "com.paysim.merchants.api.MerchantPrincipal";
}
