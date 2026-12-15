# pag — laboratório de arquitetura de pagamentos

Projeto de estudo com uma API de pagamentos em monólito modular
(`payments-api`) e um simulador de PSP separado (`psp-simulator`).

## Ferramentas deste estudo

O planejamento e a organização do desenvolvimento são feitos com o **Claude AI
Web Free**; a execução das tarefas fica a cargo do **OpenCode**.

Este projeto está sendo desenvolvido com o **OpenCode** utilizando **modelos
free**. O primeiro modelo utilizado foi o **DeepSeek V4.1 Flash Free**.

## Estado atual

**MVP de pagamentos simulados fechado na Fase 3A.** A referência de execução
é o commit `2e8950f`. O fluxo rápido abaixo demonstra criação, replay
idempotente, autorização assíncrona e captura. O desenvolvimento está
pausado; os critérios de retomada estão no [planejamento](docs/PHASES.md).

- **Fase 0 — Fundação:** concluída.
- **Fase 1 — Núcleo síncrono:** concluída (merchants, autenticação por API key,
  pagamentos, máquina de estados, histórico e idempotência).
- **Fase 2 — Integração síncrona com PSP:** concluída.
- **Fase 3 — Eventos, outbox e webhooks:** parcialmente entregue.
  - **3A — Processamento assíncrono, outbox e recuperação do broker:** concluída.
  - **3B — Webhooks:** implementação local parcial, pausada.

A API conversa com o simulador de PSP e usa Redpanda local para mensageria.
O comando `make chaos` pausa e restaura o Redpanda e verifica que um lote novo
de pagamentos converge para `AUTHORIZED`, sem chamadas ao PSP enquanto o
broker está pausado e com uma única autorização efetiva por pagamento. Requer
Docker/Compose, `curl`, `jq`, API e simulador saudáveis; usa seis pagamentos
por padrão e espera até 90 segundos pela convergência, configuráveis por
`CHAOS_PAYMENT_COUNT` e `CHAOS_MAX_WAIT_SECONDS`. O broker é restaurado também
em caso de falha ou interrupção do script. O cenário não reinicia nem limpa
banco, simulador ou volumes e não substitui a suíte completa de testes.
Webhooks e ledger ainda estão no plano. A API aceita apenas tokens simulados
`tok_...`.

## Documentação

- [`AGENTS.md`](AGENTS.md): visão geral, convenções e comandos.
- [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md): arquitetura e fronteiras.
- [`docs/DOMAIN.md`](docs/DOMAIN.md): domínio e máquina de estados.
- [`docs/API.md`](docs/API.md): contrato HTTP atual.
- [`docs/api-examples.http`](docs/api-examples.http): exemplos executáveis.
- [`docs/SIMULATOR.md`](docs/SIMULATOR.md): cenários do simulador.
- [`docs/PHASES.md`](docs/PHASES.md): fases e critérios de aceite.
- [`docs/adr/`](docs/adr/README.md): decisões registradas.

## Como subir

```bash
cp .env.example .env
make up     # sobe PostgreSQL, Redpanda, payments-api e psp-simulator
make test   # testes dos dois projetos (requer Docker)
make down
```

A chave administrativa local vem de `PAYSIM_ADMIN_API_KEY` no `.env`
(padrão de estudo: `dev-admin-key-change-me`). Swagger UI:
<http://localhost:8080/swagger-ui.html>.

## Fluxo rápido

```bash
# 1. Cria um comerciante (protegido pela chave de admin)
curl -sS -X POST http://localhost:8080/v1/admin/merchants \
  -H "Authorization: Bearer dev-admin-key-change-me" \
  -H "Content-Type: application/json" \
  -d '{"name":"Loja de exemplo"}'

# Copie o api_key da resposta e exporte:
export MERCHANT_KEY="sk_sim_..."

# 2. Aceita pagamento para autorização assíncrona (202; estado inicial PENDING)
curl -sS -X POST http://localhost:8080/v1/payments \
  -H "Authorization: Bearer $MERCHANT_KEY" \
  -H "Idempotency-Key: demo-key-1" \
  -H "Content-Type: application/json" \
  -d '{
        "amount_cents": 12990,
        "currency": "BRL",
        "method": "CARD",
        "payment_token": "tok_sim_abc123",
        "description": "Pedido 1234",
        "metadata": {"order_id":"1234"}
      }'

# 3. Repetir com a mesma chave devolve a mesma resposta
#    (header Idempotent-Replayed: true) e não duplica o pagamento.

# 4. Copie o id da resposta para PAYMENT_ID e consulte enquanto estiver PENDING
curl -sS http://localhost:8080/v1/payments/$PAYMENT_ID \
  -H "Authorization: Bearer $MERCHANT_KEY"

# 5. Ao chegar a AUTHORIZED, solicite a captura (resultado esperado CAPTURED)
curl -sS -X POST http://localhost:8080/v1/payments/$PAYMENT_ID/capture \
  -H "Authorization: Bearer $MERCHANT_KEY" \
  -H "Idempotency-Key: demo-capture-1"

# 6. Listar pagamentos
curl -sS "http://localhost:8080/v1/payments?page=0&size=20" \
  -H "Authorization: Bearer $MERCHANT_KEY"
```
