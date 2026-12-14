package com.paysim.shared.config;

import java.time.Clock;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Relógio único da aplicação.
 *
 * <p>Todo código de produção deve obter o tempo via {@link Clock} injetado,
 * nunca por {@code Instant.now()} direto. Isso permite controlar o tempo em
 * testes de expiração de idempotência.</p>
 */
@Configuration(proxyBeanMethods = false)
public class ClockConfiguration {

    @Bean
    @ConditionalOnMissingBean
    Clock clock() {
        return Clock.systemUTC();
    }
}
