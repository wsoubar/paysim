# Domínio

Este documento é um **esboço vivo** do domínio. Ele descreve a linguagem
ubíqua, as entidades principais e a máquina de estados do pagamento. O schema
físico entra sempre via Flyway; as tabelas da Fase 1 estão nas migrações V2–V4
(`merchant`, `payment`, `payment_status_history` e
`payment_idempotency_key`).

## Linguagem ubíqua

| Termo | Significado |
| --- | --- |
| **Merchant** | Comerciante que recebe pagamentos |
| **Payment** | Intenção de pagamento de um comerciante, com valor e meio |
| **Authorization** | Reserva do valor junto ao emissor/PSP |
| **Capture** | Confirmação da cobrança sobre uma autorização |
| **Settlement** | Liquidação financeira do valor capturado |
| **Refund** | Devolução total ou parcial de um pagamento capturado |
| **Cancel/Void** | Cancelamento antes da captura (ou estorno de autorização) |
| **Attempt** | Uma tentativa de comunicação com o PSP |
| **PSP** | Provedor externo simulado pelo `psp-simulator` |
| **Card token** | Referência simulada ao cartão (`tok_...`), nunca o PAN |

## Entidades (esboço)

### Merchant

- `id` (UUID)
- `name`
- `api_key_hash` (SHA-256; a chave em texto puro nunca é persistida)
- `active` (desativação invalida o acesso; o comerciante não é removido)
- `created_at`

### Payment

- `id` (UUID)
- `merchant_id` (referência lógica, sem FK entre módulos)
- `amount_cents` (`BIGINT`, > 0 e no máximo 1.000.000.000)
- `currency` (`BRL`)
- `method` (`CARD`, futuramente `PIX`, `BOLETO`)
- `payment_token` (`tok_...`) — nunca número de cartão
- `description` (opcional)
- `status` (ver máquina de estados)
- `metadata` (`jsonb`, opcional)
- `created_at`, `updated_at`
- `version` (controle de concorrência otimista com JPA)

A chave de idempotência não fica em `payment`: ela pertence à operação de
criação e é registrada em `PaymentIdempotencyKey`.

### PaymentStatusHistory

- `id` (sequencial)
- `payment_id`
- `from_status` (nulo na criação)
- `to_status`
- `reason`
- `occurred_at`

Append-only: cada transição — inclusive a criação `NULL → PENDING` — gera uma
linha. As colunas usam `from_status`/`to_status` porque `from` e `to` são
palavras reservadas em SQL.

### PaymentIdempotencyKey

- `id` (UUID)
- `merchant_id`
- `idempotency_key`
- `operation` (`CREATE_PAYMENT`)
- `request_hash` (SHA-256 do corpo canônico validado)
- `response_status`, `response_body`
- `created_at`, `expires_at`
- Restrição única em (`merchant_id`, `idempotency_key`)

### PaymentAttempt

Criada a partir da Fase 2, para registrar cada chamada ao PSP:

- `id`, `payment_id`, `attempt_number`
- `outcome` (`APPROVED`, `DECLINED`, `TIMEOUT`, `ERROR`)
- `psp_reference`, `error_code`
- `started_at`, `finished_at`

### Refund

- `id` (UUID)
- `payment_id`
- `amount_cents` (> 0)
- `status` (`PENDING`, `CONFIRMED`, `FAILED`)
- `reason`
- `psp_reference`
- `created_at`, `updated_at`

### LedgerTransaction / LedgerEntry

- `LedgerTransaction`: `id`, `type`, `reference_type`, `reference_id`,
  `created_at`
- `LedgerEntry`: `id`, `transaction_id`, `account_code`,
  `direction` (`DEBIT`/`CREDIT`), `amount_cents`, `created_at`

O ledger é **append-only** e cada transação deve ter débitos e créditos de
mesmo valor (dupla entrada).

### WebhookEndpoint / WebhookDelivery

- `WebhookEndpoint`: `id`, `merchant_id`, `url`, `secret`, `status`,
  `event_types`
- `WebhookDelivery`: `id`, `endpoint_id`, `event_id`, `status`, `attempts`,
  `next_attempt_at`, `last_response_code`, `payload`

### OutboxEvent

- `id`, `aggregate_type`, `aggregate_id`, `event_type`, `event_version`,
  `payload`, `status`, `created_at`, `published_at`

## Máquina de estados do pagamento

Estados oficiais:

| Estado | Significado | Terminal? |
| --- | --- | --- |
| `PENDING` | Pagamento criado, aguardando resposta do PSP | Não |
| `AUTHORIZED` | Valor autorizado, ainda não capturado | Não |
| `CAPTURED` | Valor capturado, aguardando liquidação | Não |
| `SETTLED` | Valor liquidado financeiramente | Sim na Fase 1 (estorno após liquidação entra na Fase 4) |
| `DECLINED` | PSP negou a autorização | Sim |
| `FAILED` | Falha técnica após esgotar tentativas | Sim |
| `REFUNDED` | Pagamento integralmente estornado | Sim |
| `CANCELED` | Cancelado antes da captura | Sim |

```mermaid
stateDiagram-v2
    [*] --> PENDING
    PENDING --> AUTHORIZED: PSP aprova
    PENDING --> DECLINED: PSP nega
    PENDING --> FAILED: falha técnica definitiva
    PENDING --> CANCELED: cancelamento antes da autorização
    AUTHORIZED --> CAPTURED: captura confirmada
    AUTHORIZED --> CANCELED: void/estorno da autorização
    CAPTURED --> SETTLED: liquidação confirmada
    CAPTURED --> REFUNDED: estorno total
    SETTLED --> [*]
    DECLINED --> [*]
    FAILED --> [*]
    CANCELED --> [*]
    REFUNDED --> [*]
```

> **Fase 1:** `SETTLED` é terminal. O estorno após a liquidação
> (`SETTLED → REFUNDED`) será introduzido na Fase 4, junto com refunds e
> ledger, em nova decisão registrada em ADR.

### Transições permitidas

| De | Para | Gatilho |
| --- | --- | --- |
| `PENDING` | `AUTHORIZED` | PSP aprova a autorização |
| `PENDING` | `DECLINED` | PSP nega a autorização |
| `PENDING` | `FAILED` | Timeout/erro técnico após esgotar tentativas |
| `PENDING` | `CANCELED` | Comerciante cancela antes da autorização |
| `AUTHORIZED` | `CAPTURED` | Captura confirmada |
| `AUTHORIZED` | `CANCELED` | Void da autorização |
| `CAPTURED` | `SETTLED` | Liquidação confirmada pelo PSP |
| `CAPTURED` | `REFUNDED` | Estorno total antes da liquidação |

Qualquer outra transição é inválida: o domínio lança
`InvalidPaymentTransitionException`, o estado atual é mantido e a borda
responde `409 invalid_transition`. A tentativa não é registrada no histórico;
apenas mudanças efetivas geram linhas append-only.

### Estornos parciais

A lista de estados original não inclui `PARTIALLY_REFUNDED`. Para não inventar
um estado sem necessidade, adotamos:

- estornos parciais são registrados em `Refund` e no ledger;
- o `Payment` permanece `CAPTURED` ou `SETTLED` enquanto o total estornado for
  menor que `amount_cents`;
- quando a soma dos estornos confirmados atinge `amount_cents`, o `Payment`
  passa a `REFUNDED`.

Se o produto precisar expor “parcialmente estornado” como estado de primeira
classe, isso será decidido em uma nova ADR.

## Invariantes

1. `amount_cents > 0` e `amount_cents <= 1_000_000_000`; valores são inteiros
   em centavos.
2. A moeda do MVP é `BRL`.
3. Mudanças de estado passam exclusivamente pela máquina de estados; nenhum
   código define `status` diretamente.
4. Estados terminais não saem do estado.
5. A soma dos estornos confirmados não pode exceder o valor capturado.
6. `(merchant_id, idempotency_key)` é único.
7. Mesma chave + mesmo payload retorna a mesma resposta com
   `Idempotent-Replayed: true`; mesma chave + payload diferente é conflito
   (HTTP 422 `idempotency_conflict`).
8. Reserva da chave, pagamento, histórico e resposta são gravados na mesma
   transação; falha em qualquer etapa desfaz a reserva.
9. A partir da Fase 3, mudança de estado e evento no outbox são gravados na
   mesma transação.
10. Nenhum dado de cartão real é persistido, logado ou emitido em evento.
11. Todo pagamento é criado e consultado no escopo do comerciante autenticado;
    `merchant_id` nunca vem do cliente.

## Eventos de domínio (esboço, Fase 3)

Envelope:

```json
{
  "event_id": "uuid",
  "event_type": "PaymentAuthorized",
  "event_version": 1,
  "occurred_at": "2026-12-14T20:00:00Z",
  "aggregate_type": "Payment",
  "aggregate_id": "uuid",
  "correlation_id": "uuid",
  "causation_id": "uuid",
  "payload": {}
}
```

Eventos previstos:

- `PaymentCreated`
- `PaymentAuthorized`
- `PaymentDeclined`
- `PaymentFailed`
- `PaymentCanceled`
- `PaymentCaptured`
- `PaymentSettled`
- `PaymentRefunded`
- `RefundConfirmed`
- `RefundFailed`

Nomes no passado, payload imutável e versionado. Consumidores devem ser
idempotentes por `event_id`.

## O que este documento não define

- Detalhes de contrato HTTP, headers e exemplos: ver [`API.md`](API.md).
- Escolha de broker e formato de serialização (Fase 3).
- Regras de PIX/boleto (Fase 5).
- Refunds, ledger e conciliação (Fase 4).
