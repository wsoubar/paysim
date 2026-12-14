package com.paysim.payments.web;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.paysim.payments.domain.InvalidPaymentTransitionException;
import com.paysim.shared.error.ProblemDetailsFactory;

/**
 * Traduz a exceção de domínio de transição inválida para {@code 409}.
 */
@RestControllerAdvice(basePackages = "com.paysim.payments")
@Order(Ordered.HIGHEST_PRECEDENCE)
public class PaymentExceptionHandler {

    private final ProblemDetailsFactory factory;

    public PaymentExceptionHandler(ProblemDetailsFactory factory) {
        this.factory = factory;
    }

    @ExceptionHandler(InvalidPaymentTransitionException.class)
    ProblemDetail handleInvalidTransition(
            InvalidPaymentTransitionException ex, HttpServletRequest request) {
        return factory.create(
                HttpStatus.CONFLICT,
                "invalid_transition",
                "Invalid state transition",
                ex.getMessage(),
                request);
    }
}
