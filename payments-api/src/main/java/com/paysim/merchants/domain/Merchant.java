package com.paysim.merchants.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Comerciante dono de pagamentos.
 *
 * <p>A API key nunca é persistida em texto puro: apenas seu hash SHA-256.
 * O comerciante não é removido; quando necessário, é desativado.</p>
 */
@Entity
@Table(name = "merchant")
public class Merchant {

    @Id
    private UUID id;

    @Column(nullable = false, length = 120)
    private String name;

    @Column(name = "api_key_hash", nullable = false, length = 64)
    private String apiKeyHash;

    @Column(nullable = false)
    private boolean active;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected Merchant() {
        // JPA
    }

    private Merchant(UUID id, String name, String apiKeyHash, boolean active, Instant createdAt) {
        this.id = Objects.requireNonNull(id, "id");
        this.name = Objects.requireNonNull(name, "name");
        this.apiKeyHash = Objects.requireNonNull(apiKeyHash, "apiKeyHash");
        this.active = active;
        this.createdAt = Objects.requireNonNull(createdAt, "createdAt");
    }

    public static Merchant create(UUID id, String name, String apiKeyHash, Instant createdAt) {
        return new Merchant(id, name, apiKeyHash, true, createdAt);
    }

    public UUID getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getApiKeyHash() {
        return apiKeyHash;
    }

    public boolean isActive() {
        return active;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
