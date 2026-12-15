package com.paysim.webhooks;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity @Table(name="webhook_delivery", uniqueConstraints=@UniqueConstraint(name="uq_webhook_delivery_endpoint_event", columnNames={"endpoint_id","event_id"}))
public class WebhookDelivery {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY) private Long id;
    @Column(name="endpoint_id",nullable=false) private UUID endpointId;
    @Column(name="event_id",nullable=false) private UUID eventId;
    @Column(name="event_type",nullable=false) private String eventType;
    @JdbcTypeCode(SqlTypes.JSON) @Column(columnDefinition="jsonb",nullable=false) private Map<String,Object> payload;
    @Column(nullable=false) private int attempts;
    @Column(name="next_attempt_at",nullable=false) private Instant nextAttemptAt;
    @Column(name="claim_token") private UUID claimToken;
    @Column(name="claimed_at") private Instant claimedAt;
    @Column(name="delivered_at") private Instant deliveredAt;
    @Column(name="exhausted_at") private Instant exhaustedAt;
    @Column(name="last_error",length=512) private String lastError;
    protected WebhookDelivery(){}
    public WebhookDelivery(UUID endpointId,UUID eventId,String eventType,Map<String,Object> payload,Instant now){this.endpointId=endpointId;this.eventId=eventId;this.eventType=eventType;this.payload=Map.copyOf(payload);this.nextAttemptAt=now;}
}
