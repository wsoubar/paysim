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
- `psp_reference` (referência da autorização no PSP, quando conhecida)
- `decline_code` (código de recusa devolvido pelo PSP, quando houver)
- `last_psp_error` (último erro de integração, ex.: `psp_timeout`,
  `circuit_open`; limpo quando o PSP confirma um estado)
- `created_at`, `updated_at`
- `version` (controle de concorrência otimista com JPA)

A chave de idempotência não fica em `payment`: ela pertence à operação
(criação, captura ou cancelamento) e é registrada em `PaymentIdempotencyKey`.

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
- `operation` (`CREATE_PAYMENT`, `CAPTURE_PAYMENT`, `CANCEL_PAYMENT`)
- `request_hash` (SHA-256 do corpo canônico validado, incluindo a operação)
- `resource_id` (pagamento afetado pela operação)
- `response_status`, `response_body` (preenchidos ao concluir; nulos enquanto
  a requisição está em andamento)
- `created_at`, `expires_at`
- Restrição única em (`merchant_id`, `operation`, `idempotency_key`): a mesma
  chave do cliente pode ser reutilizada em operações diferentes

### PaymentAttempt

Criada na Fase 2 (migração `V5`), para registrar cada tentativa de chamada ao
PSP. Append-only, sem payloads do PSP nem dados sensíveis:

- `id`, `payment_id`
- `operation` (`AUTHORIZE`, `CAPTURE`, `CANCEL`, `LOOKUP`)
- `attempt_number` (dentro da chamada lógica; retries reiniciam a numeração)
- `outcome` (`APPROVED`, `DECLINED`, `CAPTURED`, `CANCELED`, `REJECTED`,
  `TIMEOUT`, `ERROR`, `PROTOCOL_ERROR`, `UNAVAILABLE`, `CIRCUIT_OPEN`,
  `NOT_FOUND`)
- `psp_reference`, `error_code`, `detail`, `http_status`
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

- `id`, `event_id`, `aggregate_type`, `aggregate_id`, `event_type`,
  `envelope_version`, `payload`, `created_at`, `published_at`, `attempts`,
  `last_error`, `claimed_at`, `claim_token`
- O `payload` é o envelope JSON versionado por `schema_version` (mesmo valor
  de `envelope_version`); os detalhes estão em [`EVENTS.md`](EVENTS.md).

## Máquina de estados do pagamento

Estados oficiais:

| Estado | Significado | Terminal? |
| --- | --- | --- |
| `PENDING` | Pagamento criado, aguardando resposta do PSP — inclui o caso de **resultado desconhecido** (timeout/5xx esgotados), conciliável pelo admin | Não |
| `AUTHORIZED` | Valor autorizado, ainda não capturado (pode ter uma captura com resultado desconhecido pendente) | Não |
| `CAPTURED` | Valor capturado, aguardando liquidação | Não |
| `SETTLED` | Valor liquidado financeiramente | Sim (estorno após liquidação entra na Fase 4) |
| `DECLINED` | PSP negou a autorização | Sim |
| `FAILED` | Falha definitiva comprovada: PSP recusou a requisição (4xx) ou está comprovadamente indisponível (connection refused, connect timeout, CB aberto sem tentativa indeterminada prévia) | Sim |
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

> `SETTLED` é terminal por ora. O estorno após a liquidação
> (`SETTLED → REFUNDED`) será introduzido na Fase 4, junto com refunds e
> ledger, em nova decisão registrada em ADR. Na Fase 2 nenhuma transição
> parte de `SETTLED`, `DECLINED`, `FAILED`, `REFUNDED` ou `CANCELED`.

### Transições permitidas

| De | Para | Gatilho |
| --- | --- | --- |
| `PENDING` | `AUTHORIZED` | PSP aprova a autorização |
| `PENDING` | `DECLINED` | PSP nega a autorização |
| `PENDING` | `FAILED` | PSP comprovadamente não processou: recusa definitiva (4xx) ou indisponibilidade comprovada (ADR-0010). Timeout/5xx esgotados **não** vão para `FAILED` — ficam `PENDING` com `last_psp_error` para conciliação |
| `PENDING` | `CANCELED` | Comerciante cancela antes da autorização |
| `AUTHORIZED` | `CAPTURED` | Captura confirmada |
| `AUTHORIZED` | `CANCELED` | Void da autorização |
| `CAPTURED` | `SETTLED` | Liquidação confirmada pelo PSP |
| `CAPTURED` | `REFUNDED` | Estorno total antes da liquidação |

Qualquer outra transição é inválida: o domínio lança
`InvalidPaymentTransitionException`, o estado atual é mantido e a borda
responde `409 invalid_transition`. A tentativa não é registrada no histórico;
apenas mudanças efetivas geram linhas append-only.

**Resultado desconhecido no PSP (Fase 2):** quando a integração não permite
concluir se o PSP processou a operação (timeout de leitura, 5xx após retries,
resposta inválida ou CB que abriu após tentativas indeterminadas), o estado
**não muda** — nenhuma linha `PENDING → PENDING` ou `AUTHORIZED → AUTHORIZED`
é escrita no histórico. O motivo fica em `payment.last_psp_error` e em
`payment_attempt`, e a borda responde `201` com o estado atual (criação) ou
`202` (captura/cancelamento). A conciliação administrativa
(`POST /v1/admin/payments/{id}/reconcile`) consulta o PSP pela referência
externa (id do pagamento) e aplica o estado encontrado com razões
`reconciled_*`; ela é idempotente, nunca cria uma nova autorização e, se o
PSP não tiver registro, mantém o estado (`reconciled=false`).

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
6. `(merchant_id, operation, idempotency_key)` é único; a mesma chave do
   cliente pode ser reutilizada em criação, captura e cancelamento.
7. Mesma chave + mesmo payload retorna a mesma resposta com
   `Idempotent-Replayed: true`; mesma chave + payload diferente é conflito
   (HTTP 422 `idempotency_conflict`).
8. O fluxo que chama o PSP usa três passos: (tx1) reserva da chave +
   pagamento `PENDING`, commitada antes da chamada; chamada HTTP **fora** de
   transação, com chave de idempotência do PSP derivada do pagamento; (tx2)
   aplicação do resultado + resposta final da idempotência. Se a tx2 falhar
   depois que o PSP aprovou, o pagamento permanece `PENDING` e a conciliação
   resolve — nunca se reautoriza às cegas.
9. A partir da Fase 3, mudança de estado e evento no outbox são gravados na
   mesma transação.
10. Nenhum dado de cartão real é persistido, logado ou emitido em evento.
11. Todo pagamento é criado e consultado no escopo do comerciante autenticado;
    `merchant_id` nunca vem do cliente.

## Eventos de domínio (Fase 3)

O envelope, os tópicos, a chave, os eventos implementados e as garantias de
entrega estão documentados em [`EVENTS.md`](EVENTS.md). Resumo: nomes no
passado em minúsculas (`payment.authorized`, `payment.declined`,
`payment.failed`, `payment.captured`, `payment.canceled`), envelope versionado
por `schema_version`, publicação pelo transactional outbox e entrega
at-least-once; consumidores deduplicam por `event_id`.

`payment.authorization_requested`, o worker de autorização e o consumo
idempotente estão planejados para as etapas 2 e 3, conforme o mesmo
documento.

## O que este documento não define

- Detalhes de contrato HTTP, headers e exemplos: ver [`API.md`](API.md).
- Detalhes de broker, envelope e serialização de eventos: ver
  [`EVENTS.md`](EVENTS.md) e a
  [ADR-0011](adr/0011-broker-redpanda-single-node.md).
- Regras de PIX/boleto (Fase 5).
- Refunds, ledger e conciliação (Fase 4).
