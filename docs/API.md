# Contrato HTTP — Fase 3A

Base local: `http://localhost:8080`. Swagger UI em `/swagger-ui.html` e
documento OpenAPI em `/v3/api-docs`.

Todos os corpos são JSON com propriedades em `snake_case`. Datas são ISO-8601
em UTC. Valores monetários são inteiros em centavos.

## Autenticação

### Comerciante

Rotas `/v1/payments/**` exigem:

```http
Authorization: Bearer sk_sim_...
```

A API key é criada no bootstrap e exibida apenas uma vez. Apenas o hash SHA-256
fica no banco. Comerciante inativo ou chave inválida recebem `401 unauthorized`.

### Administração

Rotas `/v1/admin/**` exigem a chave operacional configurada em
`PAYSIM_ADMIN_API_KEY`:

```http
Authorization: Bearer <admin-key>
```

A chave de admin **não** autentica rotas de comerciante e vice-versa.

## Idempotência

`POST /v1/payments`, `POST /v1/payments/{id}/capture` e
`POST /v1/payments/{id}/cancel` exigem o header `Idempotency-Key`:

- 1 a 255 caracteres do conjunto `[A-Za-z0-9._:-]`.
- Mesma chave + mesmo corpo devolve a resposta original (status e corpo) com
  `Idempotent-Replayed: true` e não repete o efeito (nem uma nova cobrança no
  PSP).
- Mesma chave + corpo diferente devolve `422 idempotency_conflict`.
- Chaves são independentes por comerciante **e por operação**: a mesma chave
  pode ser usada na criação, na captura e no cancelamento.
- Requisição concorrente com a mesma chave espera brevemente a primeira
  terminar e devolve o replay; se ela não terminar a tempo, responde
  `409 idempotency_in_progress`.
- A chave expira em 24h por padrão (`PAYSIM_IDEMPOTENCY_TTL`).
- Após expirar, a chave pode ser reutilizada, inclusive com outro corpo.
- Erros de negócio e indisponibilidades não são cacheados: a reserva é
  liberada e um novo retry com a mesma chave pode prosseguir.

## Endpoints

### POST /v1/admin/merchants

Cria um comerciante. Protegido pela chave de admin.

Requisição:

```json
{
  "name": "Loja de exemplo"
}
```

Resposta `201`:

```json
{
  "id": "0f6c6f3e-0a5a-4b1e-9f0e-4f7f2f4c9a11",
  "name": "Loja de exemplo",
  "active": true,
  "created_at": "2026-12-14T18:00:00Z",
  "api_key": "sk_sim_..."
}
```

Erros: `400 validation_error`, `401 unauthorized`.

### POST /v1/payments

Aceita um pagamento para autorização assíncrona. A API grava o pagamento como
`PENDING`, registra o comando no outbox e responde `202 Accepted` com
`Location: /v1/payments/{id}`. O relay publica o comando e o worker chama o
PSP. Consulte `Location` com prazo definido. Se o pagamento continuar em
`PENDING` com `last_psp_error`, use a conciliação administrativa.

| Resultado no PSP | `status` na consulta |
| --- | --- |
| Autorização ainda não processada | `PENDING` |
| PSP confirma aprovação | `AUTHORIZED` (com `psp_reference`) |
| PSP confirma recusa | `DECLINED` (com `decline_code`) |
| Rejeição definitiva ou indisponibilidade comprovada antes do envio | `FAILED` (com `last_psp_error`) |
| Resultado desconhecido (por exemplo, timeout após envio) | `PENDING` com `last_psp_error`, sujeito a conciliação administrativa |

Headers:

```http
Authorization: Bearer sk_sim_...
Idempotency-Key: 550e8400-e29b-41d4-a716-446655440000
Content-Type: application/json
```

Requisição:

```json
{
  "amount_cents": 12990,
  "currency": "BRL",
  "method": "CARD",
  "payment_token": "tok_sim_abc123",
  "description": "Pedido 1234",
  "metadata": {
    "order_id": "1234"
  }
}
```

Regras:

- `amount_cents` entre 1 e 1.000.000.000.
- `currency` apenas `BRL`.
- `method` apenas `CARD`.
- `payment_token` no formato `tok_` + 3 a 60 caracteres alfanuméricos/underscore.
  Qualquer coisa parecida com PAN é rejeitada.
- `description` até 255 caracteres.
- `metadata` até 50 chaves.

Resposta `202` (aceita; o estado inicial é `PENDING`):

```json
{
  "id": "d9b8f5f2-6f0f-4e3a-9f5a-1c2d3e4f5a6b",
  "merchant_id": "0f6c6f3e-0a5a-4b1e-9f0e-4f7f2f4c9a11",
  "amount_cents": 12990,
  "currency": "BRL",
  "method": "CARD",
  "payment_token": "tok_sim_abc123",
  "description": "Pedido 1234",
  "status": "PENDING",
  "psp_reference": null,
  "decline_code": null,
  "last_psp_error": null,
  "metadata": {
    "order_id": "1234"
  },
  "created_at": "2026-12-14T18:01:00Z",
  "updated_at": "2026-12-14T18:01:00Z"
}
```

Replay devolve o mesmo corpo e status, com:

```http
Idempotent-Replayed: true
```

Pagamentos criados antes da autorização assíncrona preservam o replay original
`201`. Quando o replay atual é `202`, também inclui `Location`. Um timeout ou
erro após o PSP receber o comando pode deixar o resultado desconhecido; não
repita a autorização manualmente. Consulte o pagamento e use a conciliação
administrativa para buscar o estado no PSP.

Erros: `400`, `401`, `409 idempotency_in_progress`,
`422 idempotency_conflict`.

### POST /v1/payments/{id}/capture

Captura um pagamento `AUTHORIZED`. Exige `Idempotency-Key`.

- `200` com o pagamento `CAPTURED` (ou replay idempotente).
- `202` quando o resultado no PSP é desconhecido: o corpo é o pagamento no
  estado atual (normalmente `AUTHORIZED`, com `last_psp_error`) e a captura
  pode ser resolvida pela conciliação administrativa.
- `409 invalid_transition` quando o pagamento não está `AUTHORIZED` com
  referência no PSP (nenhuma chamada ao PSP é feita).
- `422 psp_rejected` quando o PSP rejeita definitivamente a captura; o estado
  não muda.
- `503 psp_unavailable` quando está provado que o PSP não recebeu a captura
  (CB aberto ou indisponível comprovado); o estado não muda e nada é
  cacheado — um novo retry pode prosseguir.
- `404 payment_not_found` para id inexistente ou de outro comerciante.

Capturas concorrentes do mesmo pagamento resultam em uma única captura
efetiva (lock otimista + chave derivada estável no PSP).

### POST /v1/payments/{id}/cancel

Cancela um pagamento `PENDING` ou `AUTHORIZED`. Exige `Idempotency-Key`.
Corpo opcional: `{"reason": "..."}` (até 255 caracteres).

- Pagamento `PENDING` **sem** referência no PSP responde `409
  authorization_in_progress` e permanece `PENDING`. A autorização pode estar
  em voo ou ter resultado desconhecido; repita o cancelamento com a mesma
  `Idempotency-Key` depois que worker ou conciliação resolver a autorização.
- A chave de idempotência não é consumida nesse `409`; a tentativa posterior
  pode usar a mesma chave e enviar o cancelamento ao PSP quando houver uma
  referência.
- Nos demais casos o cancelamento vai ao PSP; sucesso responde `200` com o
  pagamento `CANCELED`.
- Resultado desconhecido: `202` com o estado atual. Rejeição definitiva do
  PSP: `422 psp_rejected`. Indisponibilidade comprovada: `503 psp_unavailable`.
- `409 authorization_in_progress` para `PENDING` sem referência; não é seguro
  confirmar cancelamento local enquanto a autorização externa pode estar em
  voo. `409 invalid_transition` cobre estados que não admitem cancelamento
  (ex.: `DECLINED`, `CAPTURED`, `CANCELED`).

### GET /v1/payments/{id}

Retorna um pagamento do comerciante autenticado.

- `200` com o mesmo formato da criação.
- `404 payment_not_found` se não existir **ou** pertencer a outro comerciante.

Use o recurso indicado por `Location` para acompanhar a autorização com
consultas periódicas e um prazo máximo.

### POST /v1/admin/payments/{id}/reconcile

Consulta o PSP para resolver um resultado potencialmente desconhecido. Exige a
chave de admin. Não inicia uma nova autorização. Retorna `200` com o estado
observado e `reconciled` indicando se houve mudança local; se o PSP ainda não
consegue determinar o resultado, o pagamento permanece no estado atual e
`reconciled` é `false`.

Se o pagamento mudar enquanto a consulta ao PSP estiver em curso, a API
devolve o estado local atual, `reconciled: false` e
`reason: "payment_changed_during_lookup"`. Uma consulta posterior pode
verificar o novo estado.

### GET /v1/payments

Lista pagamentos do comerciante autenticado, mais recentes primeiro.

Query params:

| Param | Padrão | Regra |
| --- | --- | --- |
| `status` | — | Estado exato (`PENDING`, `AUTHORIZED`, ...) |
| `from` | — | `created_at >= from` (ISO-8601) |
| `to` | — | `created_at < to` (ISO-8601) |
| `page` | `0` | `>= 0` |
| `size` | `20` | `1..100` |

Resposta `200`:

```json
{
  "items": [
    {
      "id": "d9b8f5f2-6f0f-4e3a-9f5a-1c2d3e4f5a6b",
      "merchant_id": "0f6c6f3e-0a5a-4b1e-9f0e-4f7f2f4c9a11",
      "amount_cents": 12990,
      "currency": "BRL",
      "method": "CARD",
      "payment_token": "tok_sim_abc123",
      "description": "Pedido 1234",
      "status": "PENDING",
      "metadata": {"order_id": "1234"},
      "created_at": "2026-12-14T18:01:00Z",
      "updated_at": "2026-12-14T18:01:00Z"
    }
  ],
  "page": 0,
  "size": 20,
  "total_elements": 1,
  "total_pages": 1,
  "has_next": false
}
```

## Máquina de estados

```text
PENDING    -> AUTHORIZED | DECLINED | FAILED | CANCELED
AUTHORIZED -> CAPTURED | CANCELED
CAPTURED   -> SETTLED | REFUNDED
```

`SETTLED`, `DECLINED`, `FAILED`, `REFUNDED` e `CANCELED` são terminais no
fluxo atual. Cada mudança efetiva gera uma linha em `payment_status_history`.

## Formato de erro

Erros seguem RFC 9457 (Problem Details):

```json
{
  "type": "https://paysim.dev/errors/idempotency_conflict",
  "title": "Unprocessable entity",
  "status": 422,
  "detail": "Idempotency-Key was already used with a different request body.",
  "instance": "/v1/payments",
  "code": "idempotency_conflict"
}
```

Erros de validação incluem `errors`:

```json
{
  "type": "https://paysim.dev/errors/validation_error",
  "title": "Validation failed",
  "status": 400,
  "detail": "The request body contains invalid fields.",
  "instance": "/v1/payments",
  "code": "validation_error",
  "errors": [
    {"field": "amount_cents", "message": "amount_cents must be greater than zero"}
  ]
}
```

Códigos estáveis:

| Código | HTTP | Quando |
| --- | --- | --- |
| `unauthorized` | 401 | Chave ausente/inválida ou comerciante inativo |
| `validation_error` | 400 | Corpo/parâmetros inválidos |
| `missing_idempotency_key` | 400 | Header obrigatório ausente |
| `invalid_idempotency_key` | 400 | Formato/tamanho inválido |
| `malformed_json` | 400 | JSON inválido ou valor não suportado |
| `invalid_pagination` | 400 | `page`/`size` fora dos limites |
| `payment_not_found` | 404 | Pagamento inexistente ou de outro comerciante |
| `invalid_transition` | 409 | Transição proibida pela máquina |
| `concurrent_modification` | 409 | Conflito de lock otimista |
| `idempotency_in_progress` | 409 | Outra requisição com a mesma chave segue em andamento |
| `idempotency_conflict` | 422 | Mesma chave com corpo diferente |
| `psp_rejected` | 422 | PSP rejeitou captura ou cancelamento |
| `psp_unavailable` | 503 | Indisponibilidade comprovada ao capturar ou cancelar |
| `internal_error` | 500 | Falha inesperada, sem detalhes sensíveis |
