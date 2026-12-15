# Contrato de eventos de pagamentos

O `POST /v1/payments` grava o pagamento `PENDING`, o histórico, a resposta
idempotente e o comando de autorização na mesma transação. A resposta é
`202 Accepted` com `Location` para consulta. O worker consome o comando
publicado pelo relay e chama o PSP com a chave estável `auth-{paymentId}`.

## Tópicos e chave

| Tópico | Uso | Chave | Estado |
| --- | --- | --- | --- |
| `payments.authorization-requests` | Comandos de autorização para o worker | `payment_id` como string | Implementado |
| `payments.authorization-requests.DLT` | Comandos de autorização que falharam no consumidor | Chave original | Implementado |
| `payments.events` | Eventos de resultado publicados pelo relay do outbox | `payment_id` como string | Implementado |

Os tópicos são criados pela aplicação com três partições e fator de replicação 1, adequado ao broker local single-node. Kafka mantém mensagens de uma chave na mesma partição e na ordem de chegada ao broker. A garantia de ordem do produtor é reforçada pelo relay: ele só reivindica a cabeça não publicada de cada pagamento, inclusive durante retentativas concorrentes.

## Envelope

O valor da mensagem é o JSON persistido no outbox. `schema_version` versiona o formato do envelope; no momento seu valor é `1`. `event_type` identifica a semântica do evento e `event_id` identifica uma ocorrência única, útil para deduplicação pelo consumidor. O envelope real usa esta forma:

```json
{
  "data": {
    "reason": "psp_authorized",
    "status": "AUTHORIZED",
    "currency": "BRL",
    "payment_id": "85af760f-9a52-4b86-bbdd-b2c47e82b5d7",
    "merchant_id": "6d8e72ff-ec6d-4cab-9796-99bae5b491b1",
    "amount_cents": 2000,
    "decline_code": null,
    "psp_reference": "psp_2615a00c-56c0-48ac-9996-33fd46e2b820",
    "previous_status": "PENDING"
  },
  "event_id": "5207a421-3d88-4c87-a1f1-22420c33088a",
  "event_type": "payment.authorized",
  "occurred_at": "2026-12-15T01:22:58.507455Z",
  "aggregate_id": "85af760f-9a52-4b86-bbdd-b2c47e82b5d7",
  "aggregate_type": "payment",
  "schema_version": 1
}
```

Exemplo real consumido de `payments.events` no `make e2e` da 1.4 (pagamento
aprovado e depois cancelado). A ordem das chaves pode variar porque `payload`
é `jsonb`; consumidores devem acessar por nome.

Campos do envelope: `event_id` (UUID único e estável entre republicações),
`event_type`, `aggregate_type` (`payment`), `aggregate_id` (o `payment_id`),
`occurred_at` (instante da transição, em UTC), `schema_version` (inteiro,
hoje `1`; a coluna do banco é `envelope_version`) e `data`.

Campos de `data`: `payment_id` (igual a `aggregate_id` e à chave Kafka),
`merchant_id`, `status` (novo status, em maiúsculas), `previous_status`,
`amount_cents` (inteiro em centavos), `currency` (`BRL`), `psp_reference`
(string ou `null`), `decline_code` (string ou `null`) e `reason` (motivo
normalizado da transição). Nenhum dado de cartão ou segredo trafega no
evento.

Evoluções incompatíveis do envelope devem incrementar `schema_version` e ser tratadas explicitamente pelos consumidores. Mudanças compatíveis podem adicionar campos opcionais; consumidores devem ignorar campos desconhecidos. Mudanças no significado de um campo exigem revisão do contrato.

## Eventos

Eventos de resultado só são gravados para transições efetivas, na mesma transação que persiste estado e histórico. O rollback desfaz também a linha do outbox. Resultados desconhecidos sem transição não emitem evento.

| `event_type` | Transição | Gatilho | `reason` observado | Situação |
| --- | --- | --- | --- | --- |
| `payment.authorization_requested` | criação em `PENDING` | Comando para o worker de autorização | — | Implementado |
| `payment.authorized` | `PENDING → AUTHORIZED` | Autorização aprovada na criação ou conciliação | `psp_authorized`, `reconciled_authorized` | Implementado |
| `payment.declined` | `PENDING → DECLINED` | PSP recusa a autorização na criação ou conciliação | `psp_declined`, `reconciled_declined` | Implementado |
| `payment.failed` | `PENDING → FAILED` | Falha técnica definitiva na criação (PSP indisponível ou requisição recusada) | `psp_unavailable`, `psp_rejected` | Implementado |
| `payment.captured` | `AUTHORIZED → CAPTURED` | Captura confirmada pelo PSP ou conciliação | `psp_captured`, `reconciled_captured` | Implementado |
| `payment.canceled` | `PENDING → CANCELED` ou `AUTHORIZED → CANCELED` | Cancelamento confirmado pelo PSP, cancelamento local de `PENDING` ou conciliação | razão do comerciante, `canceled_by_merchant`, `psp_canceled`, `reconciled_canceled` | Implementado |

Na conciliação que encontra `CAPTURED` a partir de `PENDING`, são emitidos
dois eventos na mesma transação: `payment.authorized` e, em seguida,
`payment.captured`; a elegibilidade de cabeça preserva a ordem no tópico.
Cancelamento com resultado desconhecido mantém o pagamento `AUTHORIZED` e
não emite `payment.canceled` até a conciliação confirmar. Timeout ou 5xx na
criação também não emite evento de resultado: o pagamento fica `PENDING`.
`SETTLED` e `REFUNDED` pertencem a fases futuras.

## Publicação e garantias

O relay reivindica lotes em uma transação curta usando `FOR UPDATE SKIP LOCKED` e publica fora dela. O produtor usa `acks=all` e idempotência. `published_at` só é definido depois do ACK do broker; falha ou timeout registra tentativa e erro, limpa a reivindicação e deixa a linha elegível para nova tentativa.

Cada reivindicação tem `claimed_at` e token. Se o processo cair, travar ou
ficar mais tempo que o lease entre o claim e a marcação, a reivindicação
volta a ficar disponível quando ultrapassa o lease configurado
(`paysim.outbox.relay.claim-lease`, padrão `PT30S`; `PT10S` no perfil de
teste). Uma rodada seguinte pode então retomar o evento.

A entrega é pelo menos uma vez: se o broker confirmar a mensagem e a
gravação de `published_at` falhar (ou o processo cair nessa janela), o
outbox continua pendente e o relay publica novamente — imediatamente se a
marcação falhou, ou após a expiração do lease se o processo morreu.

O consumidor `payments-authorization` registra `(consumer, event_id)` em
`payment_processed_event` na transação que persiste o efeito local. Uma
reentrega após o commit pode ser confirmada sem nova autorização. Se o PSP
já respondeu, mas a transação local falhar, a nova tentativa usa a mesma
chave `auth-{paymentId}`. O listener usa confirmação por registro após
retornar do processamento. Um resultado indeterminado mantém o pagamento
`PENDING` sem marcar o comando como processado.

## Retentativas e DLT

O consumidor faz uma tentativa inicial e até duas retentativas por padrão,
com backoff de 100 ms e 200 ms. Essas tentativas são do consumidor Kafka.
Cada chamada ao PSP continua usando a política do gateway e a mesma chave
de idempotência.

Envelopes inválidos vão direto para `payments.authorization-requests.DLT`.
Falhas operacionais e resultados indeterminados vão para a DLT após
esgotarem as retentativas. A DLT conserva a chave, a partição e o payload
originais, além de metadados de origem e da falha nos headers Kafka.
O offset de origem só avança após a confirmação do envio para a DLT.
Se o envio falhar, o registro fica elegível a nova tentativa. Pagamentos
com resultado indeterminado seguem `PENDING` e podem ser conciliados.

As propriedades de backoff são `paysim.kafka.authorization.retry.max-retries`,
`initial-interval-ms` e `max-interval-ms` sob o mesmo prefixo. A propriedade
`paysim.kafka.authorization.dlt-send-timeout` configura o tempo de espera
pela confirmação da DLT, sujeito ao prazo de entrega do produtor Kafka.

## Conciliação automática

A varredura roda a cada 30 segundos após o fim da rodada anterior. Ela
seleciona pagamentos `PENDING` criados há mais de cinco minutos e consulta
o PSP por ID do pagamento, sem chamar a autorização. A seleção percorre
lotes de 100 em ordem de criação e ID. Um pagamento sem retorno conclusivo
continua elegível na próxima rodada. O endpoint administrativo permanece
disponível para consultas manuais.

As propriedades ficam sob `paysim.payments.reconciliation`: `enabled`,
`minimum-age`, `batch-size` e `poll-delay-ms`. A consulta ao PSP acontece
fora da transação de banco. A versão do pagamento é revalidada antes de
aplicar o resultado, de modo que uma resposta antiga não sobrescreva o
estado gravado por outra instância, pelo worker ou pela conciliação manual.

A primeira publicação de cada evento segue a ordem do outbox por pagamento. A cabeça pendente bloqueia eventos posteriores do mesmo pagamento durante falhas e retentativas. A chave `payment_id` direciona essas mensagens para a mesma partição. Uma duplicata pode chegar depois de um evento mais recente. Mensagens de pagamentos diferentes podem se intercalar.

## Referências

- [`adr/0011-broker-redpanda-single-node.md`](adr/0011-broker-redpanda-single-node.md): broker, tópicos, partições e chave.
- `payments-api/src/main/java/com/paysim/payments/application/PaymentEventRecorder.java`: envelope e mapeamento status → evento.
- `payments-api/src/main/java/com/paysim/payments/application/OutboxRelay.java`: claim, publicação, ACK e marcação.
- `payments-api/src/main/java/com/paysim/payments/domain/OutboxEventRepository.java`: elegibilidade de cabeça, claim, marcação e falha.
- `payments-api/src/main/resources/db/migration/V7__outbox_event.sql` e `V8__outbox_event_claim.sql`: tabela e lease.
- `payments-api/src/test/java/com/paysim/payments/PaymentOutboxIntegrationTest.java` e `OutboxRelayIntegrationTest.java`: gatilhos, commit/rollback, publicação, recuperação e ordem.
