package com.paysim.webhooks;

/** Configuração ausente ou inválida da chave AES de webhooks. */
public final class WebhookEncryptionConfigurationException extends RuntimeException {
    public WebhookEncryptionConfigurationException(String message) { super(message); }
    public WebhookEncryptionConfigurationException(String message, Throwable cause) { super(message, cause); }
}
