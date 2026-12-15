package com.paysim.webhooks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class WebhookSecretCipherTest {
    private final WebhookSecretCipher cipher = new WebhookSecretCipher(Base64.getEncoder().encodeToString(new byte[32]));

    @Test void encryptsAndDecryptsSecretWithFreshNonce() {
        var first=cipher.encrypt("webhook-secret"); var second=cipher.encrypt("webhook-secret");
        assertThat(first.ciphertext()).isNotEqualTo("webhook-secret".getBytes());
        assertThat(first.nonce()).isNotEqualTo(second.nonce());
        assertThat(cipher.decrypt(first.nonce(),first.ciphertext())).isEqualTo("webhook-secret");
    }
    @Test void rejectsMissingOrInvalidKey() {
        assertThatThrownBy(()->new WebhookSecretCipher("").encrypt("secret")).isInstanceOf(WebhookEncryptionConfigurationException.class);
        assertThatThrownBy(()->new WebhookSecretCipher(Base64.getEncoder().encodeToString(new byte[16])).encrypt("secret")).isInstanceOf(WebhookEncryptionConfigurationException.class);
    }
    @Test void detectsCiphertextTampering() {
        var encrypted=cipher.encrypt("secret"); byte[] changed=encrypted.ciphertext(); changed[0]^=1;
        assertThatThrownBy(()->cipher.decrypt(encrypted.nonce(),changed)).isInstanceOf(IllegalStateException.class);
    }
}
