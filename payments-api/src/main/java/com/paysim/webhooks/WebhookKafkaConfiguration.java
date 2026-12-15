package com.paysim.webhooks;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.util.backoff.FixedBackOff;
import java.util.Map;

/** Retentativas próprias do consumidor de webhooks; nunca publica na DLT de autorização.
 * Falha de persistência mantém a partição bloqueada até recuperação, sem confirmar offset.
 */
@Configuration(proxyBeanMethods=false)
public class WebhookKafkaConfiguration {
    @Bean
    ConcurrentKafkaListenerContainerFactory<String,String> webhookKafkaListenerContainerFactory(
            ConsumerFactory<String,String> consumerFactory) {
        var factory=new ConcurrentKafkaListenerContainerFactory<String,String>();
        factory.setConsumerFactory(consumerFactory);
        DefaultErrorHandler errorHandler = new DefaultErrorHandler(
                (record, exception) -> {
                    throw new IllegalStateException("Webhook event was not durably persisted", exception);
                },
                new FixedBackOff(500L, FixedBackOff.UNLIMITED_ATTEMPTS));
        errorHandler.setClassifications(Map.of(Exception.class, true), true);
        factory.setCommonErrorHandler(errorHandler);
        factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.RECORD);
        return factory;
    }
}
