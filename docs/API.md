# Contrato HTTP — Fase 1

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

`POST /v1/payments` exige o header `Idempotency-Key`:

- 1 a 255 caracteres do conjunto `[A-Za-z0-9._:-]`.
- Mesma chave + mesmo corpo devolve a resposta original (status e corpo) com
  `Idempotent-Replayed: true` e não cria outro pagamento.
- Mesma chave + corpo diferente devolve `422 idempotency_conflict`.
- Chaves são independentes por comerciante.
- A chave expira em 24h por padrão (`PAYSIM_IDEMPOTENCY_TTL`).
- Após expirar, a chave pode ser reutilizada, inclusive com outro corpo.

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

Cria um pagamento `PENDING` para o comerciante autenticado.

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

Resposta `201`:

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

Erros: `400`, `401`, `422 idempotency_conflict`.

### GET /v1/payments/{id}

Retorna um pagamento do comerciante autenticado.

- `200` com o mesmo formato da criação.
- `404 payment_not_found` se não existir **ou** pertencer a outro comerciante.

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

### POST /v1/admin/payments/{id}/transitions

> **Simulação temporária da Fase 1.** Não é exposto ao comerciante. Será
> removido na Fase 2, quando o `psp-simulator` decidir os estados.

Headers:

```http
Authorization: Bearer <admin-key>
```

Requisição:

```json
{
  "status": "AUTHORIZED",
  "reason": "simulated approval"
}
```

Resposta `200` com o pagamento atualizado.

- `400 invalid_status` para estado desconhecido.
- `404 payment_not_found`.
- `409 invalid_transition` para transição proibida; o estado não muda.

## Máquina de estados

```text
PENDING    -> AUTHORIZED | DECLINED | FAILED | CANCELED
AUTHORIZED -> CAPTURED | CANCELED
CAPTURED   -> SETTLED | REFUNDED
```

`SETTLED`, `DECLINED`, `FAILED`, `REFUNDED` e `CANCELED` são terminais na Fase
1. Cada mudança efetiva gera uma linha em `payment_status_history`.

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
| `invalid_status` | 400 | Estado de destino desconhecido |
| `payment_not_found` | 404 | Pagamento inexistente ou de outro comerciante |
| `invalid_transition` | 409 | Transição proibida pela máquina |
| `concurrent_modification` | 409 | Conflito de lock otimista |
| `idempotency_conflict` | 422 | Mesma chave com corpo diferente |
| `internal_error` | 500 | Falha inesperada, sem detalhes sensíveis |
