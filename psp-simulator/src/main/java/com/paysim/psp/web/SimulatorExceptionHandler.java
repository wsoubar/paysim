package com.paysim.psp.web;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import com.paysim.psp.api.PspErrorResponse;
import com.paysim.psp.application.SimulatorException;

@RestControllerAdvice
public class SimulatorExceptionHandler {

    @ExceptionHandler(SimulatorException.class)
    ResponseEntity<PspErrorResponse> handleSimulator(
            SimulatorException ex, HttpServletRequest request) {
        return ResponseEntity.status(ex.status())
                .body(new PspErrorResponse(ex.code(), ex.getMessage()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<PspErrorResponse> handleValidation(
            MethodArgumentNotValidException ex, HttpServletRequest request) {
        String message = ex.getBindingResult().getFieldErrors().stream()
                .findFirst()
                .map(error -> error.getField() + " " + error.getDefaultMessage())
                .orElse("The request body contains invalid fields.");
        return ResponseEntity.badRequest()
                .body(new PspErrorResponse("validation_error", message));
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    ResponseEntity<PspErrorResponse> handleMissingHeader(
            MissingRequestHeaderException ex, HttpServletRequest request) {
        String code = "Idempotency-Key".equalsIgnoreCase(ex.getHeaderName())
                ? "missing_idempotency_key"
                : "missing_header";
        return ResponseEntity.badRequest()
                .body(new PspErrorResponse(
                        code, "Required header '" + ex.getHeaderName() + "' is missing."));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<PspErrorResponse> handleUnreadable(
            HttpMessageNotReadableException ex, HttpServletRequest request) {
        return ResponseEntity.badRequest()
                .body(new PspErrorResponse(
                        "malformed_json", "The request body is not valid JSON."));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ResponseEntity<PspErrorResponse> handleNoResource(
            NoResourceFoundException ex, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new PspErrorResponse(
                        "resource_not_found", "No resource exists at this path."));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<PspErrorResponse> handleUnexpected(
            Exception ex, HttpServletRequest request) {
        return ResponseEntity.internalServerError()
                .body(new PspErrorResponse("internal_error", "Unexpected simulator error."));
    }
}
