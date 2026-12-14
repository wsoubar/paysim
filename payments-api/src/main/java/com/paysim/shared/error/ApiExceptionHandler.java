package com.paysim.shared.error;

import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * Traduz exceções da borda HTTP para Problem Details com códigos estáveis.
 *
 * <p>Exceções de domínio específicas de módulo são tratadas por advices
 * próprios do módulo, preservando o domínio livre de detalhes HTTP.</p>
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    private final ProblemDetailsFactory factory;

    public ApiExceptionHandler(ProblemDetailsFactory factory) {
        this.factory = factory;
    }

    @ExceptionHandler(ApiException.class)
    ProblemDetail handleApiException(ApiException ex, HttpServletRequest request) {
        return factory.create(
                ex.status(), ex.code(), titleFor(ex.status()), ex.getMessage(), request);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail handleValidation(MethodArgumentNotValidException ex, HttpServletRequest request) {
        List<Map<String, String>> errors = ex.getBindingResult().getFieldErrors().stream()
                .map(error -> Map.of(
                        "field", toSnakeCase(error.getField()),
                        "message", error.getDefaultMessage() == null
                                ? "invalid value"
                                : error.getDefaultMessage()))
                .toList();

        ProblemDetail problem = factory.create(
                HttpStatus.BAD_REQUEST,
                "validation_error",
                "Validation failed",
                "The request body contains invalid fields.",
                request);
        problem.setProperty("errors", errors);
        return problem;
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    ProblemDetail handleMethodValidation(
            HandlerMethodValidationException ex, HttpServletRequest request) {
        List<Map<String, String>> errors = ex.getParameterValidationResults().stream()
                .flatMap(result -> result.getResolvableErrors().stream()
                        .map(error -> Map.of(
                                "field", result.getMethodParameter().getParameterName() == null
                                        ? "parameter"
                                        : toSnakeCase(result.getMethodParameter().getParameterName()),
                                "message", error.getDefaultMessage() == null
                                        ? "invalid value"
                                        : error.getDefaultMessage())))
                .toList();

        ProblemDetail problem = factory.create(
                HttpStatus.BAD_REQUEST,
                "validation_error",
                "Validation failed",
                "One or more request parameters are invalid.",
                request);
        problem.setProperty("errors", errors);
        return problem;
    }

    @ExceptionHandler(ConstraintViolationException.class)
    ProblemDetail handleConstraintViolation(
            ConstraintViolationException ex, HttpServletRequest request) {
        List<Map<String, String>> errors = ex.getConstraintViolations().stream()
                .map(violation -> Map.of(
                        "field", violation.getPropertyPath().toString(),
                        "message", violation.getMessage()))
                .toList();

        ProblemDetail problem = factory.create(
                HttpStatus.BAD_REQUEST,
                "validation_error",
                "Validation failed",
                "One or more request parameters are invalid.",
                request);
        problem.setProperty("errors", errors);
        return problem;
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    ProblemDetail handleMissingHeader(
            MissingRequestHeaderException ex, HttpServletRequest request) {
        String code = "Idempotency-Key".equalsIgnoreCase(ex.getHeaderName())
                ? "missing_idempotency_key"
                : "missing_header";
        return factory.create(
                HttpStatus.BAD_REQUEST,
                code,
                "Missing header",
                "Required header '" + ex.getHeaderName() + "' is missing.",
                request);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ProblemDetail handleUnreadableBody(
            HttpMessageNotReadableException ex, HttpServletRequest request) {
        return factory.create(
                HttpStatus.BAD_REQUEST,
                "malformed_json",
                "Malformed request body",
                "The request body is not valid JSON or contains an unsupported value.",
                request);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ProblemDetail handleTypeMismatch(
            MethodArgumentTypeMismatchException ex, HttpServletRequest request) {
        return factory.create(
                HttpStatus.BAD_REQUEST,
                "invalid_parameter",
                "Invalid parameter",
                "Parameter '" + ex.getName() + "' has an invalid value.",
                request);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ProblemDetail handleNoResource(NoResourceFoundException ex, HttpServletRequest request) {
        return factory.create(
                HttpStatus.NOT_FOUND, "resource_not_found", "Resource not found",
                "No resource exists at this path.", request);
    }

    @ExceptionHandler(OptimisticLockingFailureException.class)
    ProblemDetail handleOptimisticLock(
            OptimisticLockingFailureException ex, HttpServletRequest request) {
        return factory.create(
                HttpStatus.CONFLICT,
                "concurrent_modification",
                "Concurrent modification",
                "The resource was modified concurrently. Refresh and try again.",
                request);
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail handleUnexpected(Exception ex, HttpServletRequest request) {
        log.error("Unhandled exception on {} {}", request.getMethod(), request.getRequestURI(), ex);
        return factory.create(
                HttpStatus.INTERNAL_SERVER_ERROR,
                "internal_error",
                "Internal error",
                "An unexpected error occurred.",
                request);
    }

    private static String titleFor(HttpStatus status) {
        return switch (status) {
            case BAD_REQUEST -> "Bad request";
            case UNAUTHORIZED -> "Unauthorized";
            case FORBIDDEN -> "Forbidden";
            case NOT_FOUND -> "Not found";
            case CONFLICT -> "Conflict";
            case UNPROCESSABLE_ENTITY -> "Unprocessable entity";
            case SERVICE_UNAVAILABLE -> "Service unavailable";
            default -> status.getReasonPhrase();
        };
    }

    static String toSnakeCase(String value) {
        StringBuilder result = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isUpperCase(c)) {
                if (i > 0 && value.charAt(i - 1) != '_') {
                    result.append('_');
                }
                result.append(Character.toLowerCase(c));
            } else {
                result.append(c);
            }
        }
        return result.toString();
    }
}
