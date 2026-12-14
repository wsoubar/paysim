package com.paysim.shared.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.paysim.shared.error.ProblemResponseWriter;

/**
 * Protege {@code /v1/admin/**} com a chave operacional de ambiente.
 *
 * <p>A comparação é feita em tempo constante. Se a chave não estiver
 * configurada, todos os endpoints administrativos respondem 401 (fail closed).</p>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class AdminApiKeyFilter extends OncePerRequestFilter {

    public static final String PATH_PREFIX = "/v1/admin/";

    private final byte[] adminApiKey;
    private final ProblemResponseWriter problemWriter;

    public AdminApiKeyFilter(
            @Value("${paysim.security.admin-api-key:}") String adminApiKey,
            ProblemResponseWriter problemWriter) {
        this.adminApiKey = adminApiKey.getBytes(StandardCharsets.UTF_8);
        this.problemWriter = problemWriter;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith(PATH_PREFIX);
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String presented = BearerToken.extract(request);
        boolean authorized = adminApiKey.length > 0
                && presented != null
                && MessageDigest.isEqual(
                        adminApiKey, presented.getBytes(StandardCharsets.UTF_8));

        if (!authorized) {
            response.setHeader("WWW-Authenticate", "Bearer");
            problemWriter.write(
                    request,
                    response,
                    HttpStatus.UNAUTHORIZED,
                    "unauthorized",
                    "Unauthorized",
                    "A valid admin API key is required.");
            return;
        }

        filterChain.doFilter(request, response);
    }
}
