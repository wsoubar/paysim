package com.paysim.merchants.application;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.paysim.merchants.api.MerchantPrincipal;
import com.paysim.merchants.domain.Merchant;
import com.paysim.merchants.domain.MerchantRepository;

/**
 * Serviço público do módulo de comerciantes.
 *
 * <p>Outros módulos só interagem por aqui: eles nunca acessam o repositório de
 * merchant diretamente.</p>
 */
@Service
public class MerchantService {

    private final MerchantRepository repository;
    private final ApiKeyGenerator apiKeyGenerator;
    private final Clock clock;

    public MerchantService(
            MerchantRepository repository, ApiKeyGenerator apiKeyGenerator, Clock clock) {
        this.repository = repository;
        this.apiKeyGenerator = apiKeyGenerator;
        this.clock = clock;
    }

    @Transactional
    public CreatedMerchant create(String name) {
        Instant now = clock.instant();
        String rawApiKey = apiKeyGenerator.generate();

        Merchant merchant = Merchant.create(
                UUID.randomUUID(), name.trim(), apiKeyGenerator.hash(rawApiKey), now);
        repository.save(merchant);

        return new CreatedMerchant(
                merchant.getId(),
                merchant.getName(),
                merchant.isActive(),
                merchant.getCreatedAt(),
                rawApiKey);
    }

    @Transactional(readOnly = true)
    public Optional<MerchantPrincipal> authenticate(String rawApiKey) {
        if (rawApiKey == null || rawApiKey.isBlank()) {
            return Optional.empty();
        }
        return repository
                .findByApiKeyHashAndActiveTrue(apiKeyGenerator.hash(rawApiKey))
                .map(merchant -> new MerchantPrincipal(merchant.getId(), merchant.getName()));
    }

    /** Resultado da criação: a API key em texto puro aparece apenas aqui. */
    public record CreatedMerchant(
            UUID id, String name, boolean active, Instant createdAt, String apiKey) {}
}
