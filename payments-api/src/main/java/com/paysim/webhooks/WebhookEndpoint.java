package com.paysim.webhooks;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "webhook_endpoint")
public class WebhookEndpoint {
    @Id private UUID id;
    @Column(name="merchant_id", nullable=false) private UUID merchantId;
    @Column(nullable=false, length=2048) private String url;
    @JdbcTypeCode(SqlTypes.ARRAY) @Column(name="subscribed_events", nullable=false, columnDefinition="text[]") private String[] subscribedEvents;
    @Column(name="secret_ciphertext", nullable=false) private byte[] secretCiphertext;
    @Column(name="secret_nonce", nullable=false) private byte[] secretNonce;
    @Column(nullable=false) private boolean active;
    @Column(name="created_at", nullable=false) private Instant createdAt;
    protected WebhookEndpoint() { }
    public WebhookEndpoint(UUID id, UUID merchantId, String url, Set<String> events, byte[] ciphertext, byte[] nonce, Instant createdAt) {
        this.id=id; this.merchantId=merchantId; this.url=url; this.subscribedEvents=events.toArray(String[]::new); this.secretCiphertext=ciphertext; this.secretNonce=nonce; this.createdAt=createdAt; this.active=true;
    }
    public UUID getId(){return id;} public UUID getMerchantId(){return merchantId;} public String getUrl(){return url;}
    public Set<String> getSubscribedEvents(){return Set.of(subscribedEvents);} public byte[] getSecretCiphertext(){return secretCiphertext.clone();} public byte[] getSecretNonce(){return secretNonce.clone();} public Instant getCreatedAt(){return createdAt;} public boolean isActive(){return active;}
}
