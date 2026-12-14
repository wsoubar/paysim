package com.paysim.payments.application;

import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import com.paysim.shared.error.ApiException;

/**
 * Valida o formato do header {@code Idempotency-Key}.
 *
 * <p>Limitamos a 255 caracteres e a um conjunto previsível de caracteres para
 * evitar chaves patológicas. O header ausente é tratado na borda como
 * {@code 400 missing_idempotency_key}.</p>
 */
@Component
public class IdempotencyKeyValidator {

    private static final Pattern ALLOWED = Pattern.compile("^[A-Za-z0-9._:-]{1,255}$");

    public String validate(String key) {
        if (key == null || key.isBlank()) {
            throw ApiException.badRequest(
                    "invalid_idempotency_key", "Idempotency-Key must not be blank.");
        }
        String trimmed = key.trim();
        if (!ALLOWED.matcher(trimmed).matches()) {
            throw ApiException.badRequest(
                    "invalid_idempotency_key",
                    "Idempotency-Key must have 1-255 characters from [A-Za-z0-9._:-].");
        }
        return trimmed;
    }
}
