package com.paysim.shared.security;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Extrai o token de um header {@code Authorization: Bearer <token>}.
 */
public final class BearerToken {

    private static final String PREFIX = "Bearer ";

    private BearerToken() {}

    public static String extract(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null || !header.regionMatches(true, 0, PREFIX, 0, PREFIX.length())) {
            return null;
        }
        String token = header.substring(PREFIX.length()).trim();
        return token.isEmpty() ? null : token;
    }
}
