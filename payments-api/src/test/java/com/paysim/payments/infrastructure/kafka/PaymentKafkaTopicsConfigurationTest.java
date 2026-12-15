package com.paysim.payments.infrastructure.kafka;

import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PaymentKafkaTopicsConfigurationTest {

    private final PaymentKafkaTopicsConfiguration configuration =
            new PaymentKafkaTopicsConfiguration();

    @Test
    void declaresAuthorizationRequestsTopic() {
        NewTopic topic = configuration.authorizationRequestsTopic();

        assertThat(topic.name()).isEqualTo("payments.authorization-requests");
        assertThat(PaymentKafkaTopicsConfiguration.AUTHORIZATION_REQUESTS_TOPIC)
                .isEqualTo(topic.name());
        assertThat(topic.numPartitions()).isEqualTo(3);
        assertThat(topic.replicationFactor()).isEqualTo((short) 1);
    }

    @Test
    void declaresEventsTopic() {
        NewTopic topic = configuration.paymentEventsTopic();

        assertThat(topic.name()).isEqualTo("payments.events");
        assertThat(PaymentKafkaTopicsConfiguration.EVENTS_TOPIC)
                .isEqualTo(topic.name());
        assertThat(topic.numPartitions()).isEqualTo(3);
        assertThat(topic.replicationFactor()).isEqualTo((short) 1);
    }
}
