# pag — laboratório de arquitetura de pagamentos

Projeto de estudo com uma API de pagamentos em monólito modular
(`payments-api`) e um simulador de PSP separado (`psp-simulator`).

## Ferramentas deste estudo

O planejamento e a organização do desenvolvimento são feitos com o **Claude AI
Web Free**; a execução das tarefas fica a cargo do **OpenCode**.

Este projeto está sendo desenvolvido com o **OpenCode** utilizando **modelos
free**. O primeiro modelo utilizado foi o **DeepSeek V4.1 Flash Free**.

## Estado atual

- **Fase 0 — Fundação:** concluída.
- **Fase 1 — Núcleo síncrono:** concluída (merchants, autenticação por API key,
  pagamentos, máquina de estados, histórico e idempotência).
- **Fase 2 em diante:** não iniciada.

Não há integração real com PSP, broker, webhooks ou ledger. Nenhum dado de
cartão real é aceito: apenas tokens simulados `tok_...`.

## Documentação

- [`AGENTS.md`](AGENTS.md): visão geral, convenções e comandos.
- [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md): arquitetura e fronteiras.
- [`docs/DOMAIN.md`](docs/DOMAIN.md): domínio e máquina de estados.
- [`docs/API.md`](docs/API.md): contrato HTTP da Fase 1.
- [`docs/api-examples.http`](docs/api-examples.http): exemplos executáveis.
- [`docs/SIMULATOR.md`](docs/SIMULATOR.md): cenários do simulador.
- [`docs/PHASES.md`](docs/PHASES.md): fases e critérios de aceite.
- [`docs/adr/`](docs/adr/README.md): decisões registradas.

## Como subir

```bash
cp .env.example .env
make up     # sobe postgres, payments-api e psp-simulator
make test   # testes dos dois projetos (requer Docker)
make down
```

A chave administrativa local vem de `PAYSIM_ADMIN_API_KEY` no `.env`
(padrão de estudo: `dev-admin-key-change-me`). Swagger UI:
<http://localhost:8080/swagger-ui.html>.

## Fluxo rápido da Fase 1

```bash
# 1. Cria um comerciante (protegido pela chave de admin)
curl -sS -X POST http://localhost:8080/v1/admin/merchants \
  -H "Authorization: Bearer dev-admin-key-change-me" \
  -H "Content-Type: application/json" \
  -d '{"name":"Loja de exemplo"}'

# Copie o api_key da resposta e exporte:
export MERCHANT_KEY="sk_sim_..."

# 2. Cria um pagamento PENDING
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

# 4. Consultar e listar
curl -sS http://localhost:8080/v1/payments/$PAYMENT_ID \
  -H "Authorization: Bearer $MERCHANT_KEY"
curl -sS "http://localhost:8080/v1/payments?page=0&size=20" \
  -H "Authorization: Bearer $MERCHANT_KEY"
```

O endpoint `POST /v1/admin/payments/{id}/transitions` existe apenas para
simular transições na Fase 1 e será removido quando o PSP passar a decidir os
estados.
