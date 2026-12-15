package com.paysim.webhooks;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Criptografia autenticada para segredos de endpoint; a chave vem do ambiente. */
@Component
public final class WebhookSecretCipher {
    private static final int NONCE_LENGTH = 12;
    private final String encodedKey;
    private final SecureRandom random = new SecureRandom();

    public WebhookSecretCipher(@Value("${WEBHOOK_ENCRYPTION_KEY:}") String encodedKey) {
        this.encodedKey = encodedKey;
    }

    private SecretKeySpec key() {
        if (encodedKey == null || encodedKey.isBlank()) throw new WebhookEncryptionConfigurationException("WEBHOOK_ENCRYPTION_KEY must be configured");
        byte[] bytes;
        try { bytes = Base64.getDecoder().decode(encodedKey); }
        catch (IllegalArgumentException e) { throw new WebhookEncryptionConfigurationException("WEBHOOK_ENCRYPTION_KEY must be base64", e); }
        if (bytes.length != 32) throw new WebhookEncryptionConfigurationException("WEBHOOK_ENCRYPTION_KEY must decode to 32 bytes");
        return new SecretKeySpec(bytes, "AES");
    }

    public Encrypted encrypt(String plaintext) {
        byte[] nonce = new byte[NONCE_LENGTH]; random.nextBytes(nonce);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(), new GCMParameterSpec(128, nonce));
            return new Encrypted(nonce, cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) { throw new IllegalStateException("Could not encrypt webhook secret", e); }
    }

    public String decrypt(byte[] nonce, byte[] ciphertext) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, nonce));
            return new String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) { throw new IllegalStateException("Could not decrypt webhook secret", e); }
    }

    public record Encrypted(byte[] nonce, byte[] ciphertext) { }
}
