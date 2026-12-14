package com.paysim.psp;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Health check do simulador.
 *
 * <p>A Fase 0 expõe apenas o necessário para orquestração local. Os cenários
 * de pagamento entram na Fase 2.</p>
 */
@RestController
public class HealthController {

    @GetMapping("/health")
    public Map<String, String> health() {
        return Map.of("status", "UP");
    }
}
