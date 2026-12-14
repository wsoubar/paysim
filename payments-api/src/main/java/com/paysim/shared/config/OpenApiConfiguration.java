package com.paysim.shared.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Metadados do OpenAPI e os dois esquemas de autenticação por bearer token.
 */
@Configuration(proxyBeanMethods = false)
public class OpenApiConfiguration {

    @Bean
    OpenAPI paysimOpenApi() {
        SecurityScheme merchantKey = new SecurityScheme()
                .type(SecurityScheme.Type.HTTP)
                .scheme("bearer")
                .bearerFormat("merchant API key")
                .description("API key do comerciante, devolvida uma única vez no bootstrap.");

        SecurityScheme adminKey = new SecurityScheme()
                .type(SecurityScheme.Type.HTTP)
                .scheme("bearer")
                .bearerFormat("admin API key")
                .description("Chave operacional configurada em PAYSIM_ADMIN_API_KEY.");

        return new OpenAPI()
                .info(new Info()
                        .title("paysim payments API")
                        .version("v1")
                        .description("""
                                API de pagamentos para estudo de idempotência, máquina de estados
                                e consistência. Nenhum dado de cartão real é aceito: apenas tokens
                                simulados no formato tok_... .
                                """))
                .components(new Components()
                        .addSecuritySchemes("merchantApiKey", merchantKey)
                        .addSecuritySchemes("adminApiKey", adminKey));
    }
}
