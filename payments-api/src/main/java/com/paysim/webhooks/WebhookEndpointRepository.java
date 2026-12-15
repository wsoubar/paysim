package com.paysim.webhooks;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface WebhookEndpointRepository extends JpaRepository<WebhookEndpoint, UUID> {
    List<WebhookEndpoint> findAllByMerchantIdOrderByCreatedAt(UUID merchantId);
    List<WebhookEndpoint> findAllByMerchantIdAndActiveTrueOrderByCreatedAt(UUID merchantId);
}
