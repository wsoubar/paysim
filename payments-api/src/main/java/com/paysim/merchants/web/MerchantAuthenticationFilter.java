package com.paysim.merchants.web;

import java.io.IOException;
import java.util.Optional;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.paysim.merchants.api.MerchantPrincipal;
import com.paysim.merchants.application.MerchantService;
import com.paysim.shared.error.ProblemResponseWriter;
import com.paysim.shared.security.BearerToken;

/**
 * Autentica o comerciante nas rotas de pagamentos e de endpoints de webhook.
 *
 * <p>Em caso de sucesso, publica o {@link MerchantPrincipal} como atributo da
 * requisição. Os controllers são obrigados a derivar o {@code merchant_id} do
 * principal, nunca do body.</p>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class MerchantAuthenticationFilter extends OncePerRequestFilter {

    public static final String PATH_PREFIX = "/v1/payments";
    private static final String WEBHOOK_ENDPOINTS_PATH = "/v1/webhook-endpoints";

    private final MerchantService merchantService;
    private final ProblemResponseWriter problemWriter;

    public MerchantAuthenticationFilter(
            MerchantService merchantService, ProblemResponseWriter problemWriter) {
        this.merchantService = merchantService;
        this.problemWriter = problemWriter;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return !path.startsWith(PATH_PREFIX)
                && !path.equals(WEBHOOK_ENDPOINTS_PATH)
                && !path.startsWith(WEBHOOK_ENDPOINTS_PATH + "/");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        Optional<MerchantPrincipal> principal =
                merchantService.authenticate(BearerToken.extract(request));

        if (principal.isEmpty()) {
            response.setHeader("WWW-Authenticate", "Bearer");
            problemWriter.write(
                    request,
                    response,
                    HttpStatus.UNAUTHORIZED,
                    "unauthorized",
                    "Unauthorized",
                    "A valid and active merchant API key is required.");
            return;
        }

        request.setAttribute(MerchantPrincipal.REQUEST_ATTRIBUTE, principal.get());
        filterChain.doFilter(request, response);
    }
}
