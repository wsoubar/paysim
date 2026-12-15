package com.paysim.webhooks;

import static org.mockito.Mockito.*;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

class WebhookEventListenerTest {
    @Test void fansOutOnlyToEndpointsBelongingToEventMerchant() {
        UUID merchant=UUID.randomUUID(), endpointId=UUID.randomUUID(), event=UUID.randomUUID();
        WebhookEndpointRepository endpoints=mock(WebhookEndpointRepository.class);
        WebhookDeliveryRepository ignored=mock(WebhookDeliveryRepository.class);
        JdbcTemplate jdbc=mock(JdbcTemplate.class);
        WebhookEndpoint endpoint=new WebhookEndpoint(endpointId,merchant,"https://example.test/hook",Set.of("payment.authorized"),new byte[]{1},new byte[]{1},Instant.EPOCH);
        when(endpoints.findAllByMerchantIdAndActiveTrueOrderByCreatedAt(merchant)).thenReturn(java.util.List.of(endpoint));
        WebhookEventListener listener=new WebhookEventListener(endpoints,ignored,Clock.fixed(Instant.EPOCH, ZoneOffset.UTC),new ObjectMapper(),jdbc);
        listener.receive("{\"event_id\":\""+event+"\",\"event_type\":\"payment.authorized\",\"occurred_at\":\"2026-12-15T00:00:00Z\",\"schema_version\":1,\"data\":{\"merchant_id\":\""+merchant+"\"}}");
        verify(endpoints).findAllByMerchantIdAndActiveTrueOrderByCreatedAt(merchant);
        verify(jdbc).update(contains("ON CONFLICT (endpoint_id,event_id) DO NOTHING"),eq(endpointId),eq(event),eq("payment.authorized"),anyString(),eq(java.sql.Timestamp.from(Instant.EPOCH)));
        verify(endpoints,never()).findAll();
    }

    @Test void rejectsEventWithoutMerchantBeforeLookingUpEndpoints() {
        WebhookEndpointRepository endpoints=mock(WebhookEndpointRepository.class);
        WebhookEventListener listener=new WebhookEventListener(endpoints,mock(WebhookDeliveryRepository.class),Clock.systemUTC(),new ObjectMapper(),mock(JdbcTemplate.class));
        org.assertj.core.api.Assertions.assertThatThrownBy(()->listener.receive("{\"event_id\":\""+UUID.randomUUID()+"\",\"event_type\":\"payment.authorized\",\"data\":{}}"))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(endpoints);
    }
}
