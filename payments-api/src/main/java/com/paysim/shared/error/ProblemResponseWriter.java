package com.paysim.shared.error;

import java.io.IOException;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;

import tools.jackson.databind.ObjectMapper;

/**
 * Escreve Problem Details diretamente na resposta, para uso em filtros que
 * executam antes do {@code DispatcherServlet} (onde {@code @RestControllerAdvice}
 * não atua).
 */
@Component
public class ProblemResponseWriter {

    private final ObjectMapper objectMapper;
    private final ProblemDetailsFactory factory;

    public ProblemResponseWriter(ObjectMapper objectMapper, ProblemDetailsFactory factory) {
        this.objectMapper = objectMapper;
        this.factory = factory;
    }

    public void write(
            HttpServletRequest request,
            HttpServletResponse response,
            HttpStatus status,
            String code,
            String title,
            String detail)
            throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        objectMapper.writeValue(
                response.getOutputStream(),
                factory.create(status, code, title, detail, request.getRequestURI()));
    }
}
