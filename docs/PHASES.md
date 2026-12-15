# Fases e critérios de aceite

O projeto avança **uma fase por vez**. Nenhuma fase começa antes de todos os
critérios de aceite da fase anterior estarem cumpridos, testados e
documentados. Funcionalidades de fases futuras não devem ser antecipadas.

Legenda: ✅ concluída · ⏸ pausada · ⬜ não iniciada

| Fase | Tema | Status |
| --- | --- | --- |
| 0 | Fundação | ✅ |
| 1 | Núcleo síncrono | ✅ |
| 2 | Simulador de PSP + resiliência | ✅ |
| 3 | Eventos, outbox e webhooks | ⏸ (3A concluída; 3B pausada) |
| 4 | Ledger, refunds e conciliação | ⬜ |
| 5 | PIX e boleto | ⬜ |
| 6 | Observabilidade e carga | ⬜ |
| 7 | Endurecimento | ⬜ |

## Fechamento do MVP

O MVP fica no commit `2e8950f`, com as fases 0, 1, 2 e 3A concluídas.
A demonstração cobre cadastro de comerciante, autorização simulada
assíncrona, replay idempotente, consulta e captura. As evidências de testes,
E2E e recuperação do broker estão no [registro da 3A](fases/FASE-3A-ANDAMENTO.md).

As fases restantes ficam sem data de execução. Os critérios de aceite
abaixo continuam como referência para a retomada.

| Fase | Quando retomar e o que fechar |
| --- | --- |
| 3B | Quando houver um consumidor que precise de notificações. Resolver a corrida entre captura e webhook de cancelamento, validar assinatura, deduplicação e retentativas no E2E integrado e consolidar contrato e ADR. Veja o [checkpoint local](fases/FASE-3B-ANDAMENTO.md). |
| 4 | Quando o estudo precisar demonstrar escrituração de dupla entrada, estornos e conciliação financeira. |
| 5 | Quando houver um cenário de demonstração para PIX ou boleto. |
| 6 | Quando houver uma pergunta de desempenho ou operação que precise de métricas, rastreamento ou testes de carga. |
| 7 | Quando houver um ambiente compartilhado ou uma necessidade concreta de endurecimento. |

---

## Fase 0 — Fundação

### Objetivo

Criar a base do monorepo, os dois esqueletos Spring Boot, a conexão com
PostgreSQL, o Flyway, os testes de fundação, o Docker Compose e a documentação
de arquitetura/processo. **Sem regras de pagamento.**

### Entregáveis

- Monorepo com `payments-api/`, `psp-simulator/`, `docs/`, `docs/adr/`.
- `payments-api` com Actuator, datasource PostgreSQL, Flyway baseline e
  pacotes dos módulos (`payments`, `merchants`, `ledger`, `refunds`,
  `webhooks`, `shared`) documentados por `package-info.java`.
- Perfis `dev` e `test`.
- `psp-simulator` com apenas `GET /health`.
- `docker-compose.yml` com profile `core` (PostgreSQL, API e simulador),
  healthchecks, volume e variáveis via `.env`/`.env.example`.
- Teste de integração com Testcontainers provando que o Flyway rodou.
- Teste de fumaça dos health checks.
- CI do GitHub Actions com build + testes.
- `Makefile` com `up`, `down`, `test`, `logs`.
- `AGENTS.md`, `ARCHITECTURE.md`, `DOMAIN.md`, `SIMULATOR.md`, `PHASES.md` e
  ADRs iniciais.

### Critérios de aceite

- [x] `docker compose --profile core up` sobe os três serviços e todos ficam
      `healthy`.
- [x] `make test` (ou equivalente) roda verde, incluindo o teste com
      Testcontainers.
- [x] CI configurado e executando build + testes.
- [x] `AGENTS.md` e `docs/` criados e coerentes entre si.
- [x] Nenhuma regra de pagamento, tabela de domínio ou chamada real ao PSP foi
      implementada.
- [x] Nenhum dado de cartão real; apenas tokens `tok_...`.

### Fora de escopo

Endpoints de pagamento, máquina de estados implementada, simulador com
cenários, eventos, ledger, Redis, broker, observabilidade e autenticação.

---

## Fase 1 — Núcleo síncrono

### Objetivo

Implementar o fluxo síncrono básico de pagamento com persistência,
idempotência e máquina de estados, **sem** integrar com o PSP: na Fase 1 as
transições são simuladas por um comando administrativo temporário.

### Entregáveis

- `POST /v1/admin/merchants` protegido por chave de admin, devolvendo a API key
  do comerciante uma única vez.
- Autenticação `Authorization: Bearer <api_key>` nas rotas de pagamento, com
  isolamento por comerciante.
- `POST /v1/payments` com `Idempotency-Key` obrigatório.
- `GET /v1/payments/{id}`.
- `GET /v1/payments?status=&from=&to=&page=&size=` paginado e escopado.
- Endpoint temporário `POST /v1/admin/payments/{id}/transitions`, protegido
  pela chave de admin, para simular o PSP na Fase 1.
- Máquina de estados no domínio com histórico append-only.
- Persistência PostgreSQL via Flyway (`merchant`, `payment`,
  `payment_status_history`, `payment_idempotency_key`).
- Tratamento de erros RFC 9457 com códigos estáveis.
- Validação de entrada e testes de domínio/integração, incluindo concorrência.
- OpenAPI/Swagger, contrato HTTP e ADRs.
- Autenticação básica antecipada da Fase 7; a Fase 7 permanece com o
  endurecimento (rate limit, auditoria, rotação de segredos etc.).

### Critérios de aceite

- [x] Mesma `Idempotency-Key` + mesmo payload retorna a mesma resposta e cria
      apenas um pagamento; payload diferente retorna `422
      idempotency_conflict`.
- [x] Requisições concorrentes com a mesma chave criam apenas um pagamento
      (garantia no banco).
- [x] Transições inválidas retornam `409` e não alteram o estado.
- [x] Valores inválidos (zero, negativo, acima do máximo, moeda não suportada)
      são rejeitados.
- [x] Um comerciante não acessa pagamentos de outro.
- [x] Nenhum dado de cartão é persistido/logado; apenas `tok_...`.
- [x] Testes unitários e de integração verdes, incluindo rollback da reserva
      idempotente e corrida de chave expirada.
- [x] `/v3/api-docs` e `/swagger-ui.html` funcionam com Spring Boot 4.2.
- [x] Contrato e decisões documentados (API.md e ADRs 0004–0008).

### Fora de escopo

Chamadas HTTP reais ao PSP, retries, circuit breaker, eventos, webhooks,
ledger, refunds, PIX/boleto, rate limiting e auditoria de produção.

---

## Fase 2 — Simulador de PSP + resiliência

### Objetivo

Fazer o `payments-api` conversar com o `psp-simulator` por HTTP e sobreviver a
falhas: timeout, erro 500, lentidão e respostas ambíguas.

### Entregáveis

- Endpoints e cenários mágicos do simulador descritos em `SIMULATOR.md`.
- Cliente HTTP do PSP com timeouts explícitos.
- Retries apenas quando seguros (com chave de idempotência do PSP).
- Circuit breaker e métricas básicas com Resilience4j.
- Mapeamento de respostas do PSP para estados do pagamento.
- Registro de tentativas (`PaymentAttempt`).
- Testes de integração usando o simulador em container.

### Critérios de aceite

- [x] Cenários aprovado, negado, timeout e erro 500 funcionam de ponta a ponta.
- [x] Resultados desconhecidos (timeout/5xx esgotados) **não** vão para `FAILED`;
  permanecem `PENDING` (criação) ou `AUTHORIZED` (captura/cancelamento) com `last_psp_error`,
  conciliável pelo admin via `POST /v1/admin/payments/{id}/reconcile`.
- [x] Retries não duplicam cobranças (chave estável `auth-{paymentId}`).
- [x] Circuit breaker abre e fecha conforme configuração, com teste.
- [x] `docker compose --profile core up` mantém os três serviços saudáveis.
- [x] Testes verdes; decisões relevantes em ADR (0009, 0010).

### Fora de escopo

Eventos/outbox, webhooks, ledger, refunds, PIX/boleto, observabilidade completa.

---

## Fase 3 — Eventos, outbox e webhooks

### Estado de execução

- **Fase 3A — processamento assíncrono, outbox, consumidor, retentativas,
  conciliação automática e recuperação integrada do broker:** implementação
  concluída. A validação registrada inclui
  `make chaos` com Redpanda real, lote padrão de seis pagamentos convergindo
  para `AUTHORIZED`, nenhuma chamada ao PSP durante a pausa e uma autorização
  efetiva por pagamento.
- **Fase 3B — webhooks de entrada e saída:** pausada com um checkpoint em commit local.
  O [checkpoint da 3B](fases/FASE-3B-ANDAMENTO.md) registra a implementação
  parcial e as validações pendentes para o aceite da Fase 3.

`make chaos` requer Docker/Compose, `curl`, `jq` e API/PSP saudáveis. Cria
comerciante e pagamentos novos, sem resetar banco, simulador ou volumes;
pausa e restaura o serviço Redpanda, inclusive no tratamento de saída do
script. O tamanho do lote e o prazo de convergência são configuráveis por
`CHAOS_PAYMENT_COUNT` e `CHAOS_MAX_WAIT_SECONDS` (padrões: 6 e 90 segundos).
O cenário cobre recuperação da indisponibilidade do broker nesse fluxo; não
substitui `make test`/`make e2e` nem valida a entrega de webhooks da 3B.

### Objetivo

Publicar eventos de domínio de forma confiável e notificar comerciantes por
webhooks, tolerando atraso, duplicidade e falhas de entrega.

### Entregáveis

- Eventos de domínio versionados.
- Transactional outbox e relay para o broker (RabbitMQ ou Redpanda — ADR).
- Consumidores idempotentes (ledger e webhooks).
- Cadastro de endpoints de webhook por comerciante.
- Entrega com HMAC, retentativas, backoff e DLQ.
- Cenários de webhook atrasado e duplicado no simulador.

### Critérios de aceite

- [ ] Mudança de estado e evento no outbox são atômicas (mesma transação).
- [ ] Nenhum evento é perdido em restart do relay; entrega é at-least-once.
- [ ] Webhook duplicado não causa efeito duplicado no consumidor.
- [ ] Assinatura HMAC é validada e documentada.
- [ ] Atraso e duplicidade do simulador são exercitados em testes.
- [ ] Testes verdes; ADR do broker e do contrato de eventos.

### Fora de escopo

Ledger completo, refunds, PIX/boleto, observabilidade de produção.

---

## Fase 4 — Ledger de dupla entrada, refunds e conciliação

### Objetivo

Garantir integridade financeira: todo fato monetário vira lançamento
contábil balanceado; estornos respeitam limites; divergências são detectadas.

### Entregáveis

- Contas e lançamentos de dupla entrada (append-only).
- Estornos totais e parciais.
- Atualização do estado do pagamento para `REFUNDED` apenas no estorno total.
- Relatório/rotina de conciliação entre pagamentos, refunds e ledger.
- Testes de invariantes e conciliação.

### Critérios de aceite

- [ ] Cada captura/liquidação/estorno gera lançamentos balanceados
      (débitos = créditos).
- [ ] Soma dos estornos nunca excede o valor capturado.
- [ ] Estorno total leva o pagamento a `REFUNDED`; parcial mantém o estado
      atual.
- [ ] Conciliação detecta divergência injetada de propósito.
- [ ] Testes verdes; decisões contábeis em ADR.

---

## Fase 5 — PIX e boleto

### Objetivo

Adicionar meios de pagamento assíncronos, com ciclos de vida próprios e
confirmação posterior.

### Entregáveis

- Suporte a `PIX` e `BOLETO` no domínio e na API.
- Geração de QR code (PIX) e código de boleto simulados.
- Expiração, confirmação e cancelamento.
- Cenários correspondentes no simulador.
- Testes de máquina de estados para meios assíncronos.

### Critérios de aceite

- [ ] Pagamento PIX/boleto percorre `PENDING` → `AUTHORIZED`/`CAPTURED` conforme
      confirmação do PSP.
- [ ] Expiração e cancelamento são tratados sem transições inválidas.
- [ ] Webhooks de confirmação são idempotentes.
- [ ] Testes verdes; contratos documentados.

---

## Fase 6 — Observabilidade e carga

### Objetivo

Tornar o sistema observável e medir comportamento sob carga.

### Entregáveis

- OpenTelemetry (traces e métricas) no `payments-api` e no simulador.
- Prometheus + Grafana com dashboards.
- Logs estruturados com correlação.
- Testes de carga com k6 (cenários de sucesso, negação, timeout).
- SLOs e relatório de carga.

### Critérios de aceite

- [ ] Uma requisição de pagamento é rastreável de ponta a ponta.
- [ ] Métricas de latência, erro e saturação disponíveis nos dashboards.
- [ ] Teste de carga documentado, com resultados e limites identificados.
- [ ] Nenhuma perda de atualização ou cobrança duplicada sob carga.
- [ ] Alertas básicos definidos.

---

## Fase 7 — Endurecimento

### Objetivo

Reduzir a superfície de risco e aproximar o projeto de práticas de produção.

### Entregáveis

- Endurecimento da autenticação e autorização por comerciante (a base por API
  key já existe desde a Fase 1).
- Rate limiting.
- Auditoria de operações sensíveis.
- Gestão de segredos e rotação.
- Security headers, validação de entrada e dependências verificadas.
- Revisão de logs para eliminação de dados sensíveis.

### Critérios de aceite

- [ ] Requisições sem credencial válida são rejeitadas.
- [ ] Cada comerciante só acessa seus próprios recursos.
- [ ] Rate limit responde `429` conforme política.
- [ ] Auditoria registra quem fez o quê e quando, sem dados sensíveis.
- [ ] Nenhum segredo versionado; `.env` fora do repositório.
- [ ] Testes de segurança e regressão verdes.
