package com.paysim.webhooks;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface WebhookDeliveryRepository extends JpaRepository<WebhookDelivery,Long> {
    boolean existsByEndpointIdAndEventId(UUID endpointId, UUID eventId);
}
