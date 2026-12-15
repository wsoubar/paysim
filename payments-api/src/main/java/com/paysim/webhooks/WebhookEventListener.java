package com.paysim.webhooks;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.ObjectMapper;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/** Fan-out durável dos eventos de pagamento para os endpoints inscritos. */
@Component
public class WebhookEventListener {
    private final WebhookEndpointRepository endpoints;
    private final WebhookDeliveryRepository deliveries;
    private final Clock clock;
    private final ObjectMapper mapper;
    private final JdbcTemplate jdbc;
    public WebhookEventListener(WebhookEndpointRepository endpoints,WebhookDeliveryRepository deliveries,Clock clock,ObjectMapper mapper,JdbcTemplate jdbc){this.endpoints=endpoints;this.deliveries=deliveries;this.clock=clock;this.mapper=mapper;this.jdbc=jdbc;}

    @KafkaListener(topics="payments.events",groupId="webhook-delivery",containerFactory="webhookKafkaListenerContainerFactory",autoStartup="${paysim.webhooks.kafka.enabled:true}")
    @Transactional
    public void receive(String raw) {
        Map<String,Object> envelope;
        try { envelope=mapper.readValue(raw, new tools.jackson.core.type.TypeReference<>() {}); }
        catch (Exception e) { throw new IllegalArgumentException("Invalid payment event JSON", e); }
        Object id=envelope.get("event_id"), type=envelope.get("event_type");
        if(id==null||type==null) throw new IllegalArgumentException("Invalid payment event envelope");
        Object dataObject=envelope.get("data");
        if(!(dataObject instanceof Map<?,?> data) || data.get("merchant_id")==null) throw new IllegalArgumentException("Payment event has no merchant_id");
        UUID eventId=UUID.fromString(id.toString()); String eventType=type.toString(); Instant now=clock.instant();
        UUID merchantId;
        try { merchantId=UUID.fromString(data.get("merchant_id").toString()); }
        catch (IllegalArgumentException e) { throw new IllegalArgumentException("Payment event merchant_id is invalid",e); }
        Map<String,Object> payload=Map.copyOf(envelope);
        for(WebhookEndpoint endpoint:endpoints.findAllByMerchantIdAndActiveTrueOrderByCreatedAt(merchantId)) {
            if(!endpoint.getSubscribedEvents().contains(eventType)) continue;
            jdbc.update("INSERT INTO webhook_delivery(endpoint_id,event_id,event_type,payload,next_attempt_at) VALUES (?,?,?,?::jsonb,?) ON CONFLICT (endpoint_id,event_id) DO NOTHING",endpoint.getId(),eventId,eventType,raw,java.sql.Timestamp.from(now));
        }
    }
}
