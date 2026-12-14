package com.paysim.psp.web;

import java.util.List;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.paysim.psp.api.FailureRateRequest;
import com.paysim.psp.api.IntermittentFailuresRequest;
import com.paysim.psp.api.LatencyRequest;
import com.paysim.psp.api.PspRequestLog;
import com.paysim.psp.api.SimulatorConfigResponse;
import com.paysim.psp.api.TimeoutDelayRequest;
import com.paysim.psp.application.PspSimulatorService;

@RestController
@RequestMapping("/sim/admin")
@Tag(name = "PSP — Admin (simulação)")
public class SimAdminController {

    private final PspSimulatorService service;

    public SimAdminController(PspSimulatorService service) {
        this.service = service;
    }

    @GetMapping("/requests")
    @Operation(summary = "Lista as requisições recebidas, mais recentes primeiro")
    public List<PspRequestLog> requests(
            @RequestParam(required = false) String reference,
            @RequestParam(defaultValue = "100") int limit) {
        int boundedLimit = Math.max(1, Math.min(limit, 1000));
        return service.requests(reference, boundedLimit);
    }

    @GetMapping("/config")
    @Operation(summary = "Mostra a configuração efetiva do simulador")
    public SimulatorConfigResponse config() {
        return service.config();
    }

    @PostMapping("/latency")
    @Operation(summary = "Ajusta a latência global")
    public SimulatorConfigResponse latency(@Valid @RequestBody LatencyRequest request) {
        return service.updateLatency(request.latencyMs());
    }

    @PostMapping("/failure-rate")
    @Operation(summary = "Ajusta a taxa de erro 500 aleatório")
    public SimulatorConfigResponse failureRate(@Valid @RequestBody FailureRateRequest request) {
        return service.updateErrorRate(request.errorRate());
    }

    @PostMapping("/timeout-delay")
    @Operation(summary = "Ajusta o atraso dos cenários de timeout")
    public SimulatorConfigResponse timeoutDelay(@Valid @RequestBody TimeoutDelayRequest request) {
        return service.updateTimeoutDelay(request.timeoutDelayMs());
    }

    @PostMapping("/intermittent-failures")
    @Operation(summary = "Ajusta quantas chamadas falham no cenário 52")
    public SimulatorConfigResponse intermittentFailures(
            @Valid @RequestBody IntermittentFailuresRequest request) {
        return service.updateIntermittentFailures(request.failures());
    }

    @PostMapping("/reset")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Apaga autorizações, chaves, contadores e requisições")
    public ResponseEntity<Void> reset() {
        service.reset();
        return ResponseEntity.noContent().build();
    }
}
