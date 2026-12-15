package com.paysim.payments.infrastructure.kafka;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/**
 * Tópicos Kafka do módulo de pagamentos (ADR-0011).
 *
 * <p>{@code payments.authorization-requests} recebe os comandos de
 * autorização consumidos pelo worker (Fase 3A, etapa 2);
 * {@code payments.events} recebe os eventos de resultado publicados pelo
 * relay a partir do outbox (etapa 1.3). Os dois são criados na subida da
 * aplicação pelo {@code KafkaAdmin} do Spring Kafka.</p>
 *
 * <p>Nos dois tópicos a chave da mensagem é sempre o {@code payment_id}
 * (como string): as mensagens de um mesmo pagamento caem na mesma partição
 * e preservam a ordem de chegada ao broker. Fator de replicação 1 porque o
 * broker local é single-node.</p>
 */
@Configuration(proxyBeanMethods = false)
public class PaymentKafkaTopicsConfiguration {

    public static final String AUTHORIZATION_REQUESTS_TOPIC = "payments.authorization-requests";

    public static final String AUTHORIZATION_REQUESTS_DLT_TOPIC =
            AUTHORIZATION_REQUESTS_TOPIC + ".DLT";

    public static final String EVENTS_TOPIC = "payments.events";

    static final int PARTITIONS = 3;

    static final int REPLICATION_FACTOR = 1;

    @Bean
    NewTopic authorizationRequestsTopic() {
        return TopicBuilder.name(AUTHORIZATION_REQUESTS_TOPIC)
                .partitions(PARTITIONS)
                .replicas(REPLICATION_FACTOR)
                .build();
    }

    @Bean
    NewTopic authorizationRequestsDltTopic() {
        return TopicBuilder.name(AUTHORIZATION_REQUESTS_DLT_TOPIC)
                .partitions(PARTITIONS)
                .replicas(REPLICATION_FACTOR)
                .build();
    }

    @Bean
    NewTopic paymentEventsTopic() {
        return TopicBuilder.name(EVENTS_TOPIC)
                .partitions(PARTITIONS)
                .replicas(REPLICATION_FACTOR)
                .build();
    }
}
