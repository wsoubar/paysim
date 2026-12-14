package com.paysim.payments.application;

import org.junit.jupiter.api.Test;

import com.paysim.shared.error.ApiException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IdempotencyKeyValidatorTest {

    private final IdempotencyKeyValidator validator = new IdempotencyKeyValidator();

    @Test
    void acceptsCommonKeyFormats() {
        assertThat(validator.validate("550e8400-e29b-41d4-a716-446655440000"))
                .isEqualTo("550e8400-e29b-41d4-a716-446655440000");
        assertThat(validator.validate("order_1234:attempt.1")).isEqualTo("order_1234:attempt.1");
    }

    @Test
    void trimsSurroundingSpaces() {
        assertThat(validator.validate("  key-1  ")).isEqualTo("key-1");
    }

    @Test
    void rejectsBlankKeys() {
        assertThatThrownBy(() -> validator.validate("   "))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).code())
                        .isEqualTo("invalid_idempotency_key"));
    }

    @Test
    void rejectsTooLongKeys() {
        assertThatThrownBy(() -> validator.validate("a".repeat(256)))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void rejectsUnsupportedCharacters() {
        assertThatThrownBy(() -> validator.validate("key with spaces"))
                .isInstanceOf(ApiException.class);
    }
}
