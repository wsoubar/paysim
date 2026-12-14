# Simulador de PSP

## Objetivo

O `psp-simulator` representa o provedor externo de pagamentos. Ele existe para
que o `payments-api` seja exercitado contra um serviço **não confiável de
propósito**: lento, instável, duplicado e sujeito a erros.

Ele não processa dinheiro real, não fala com bandeiras e não aceita dados de
cartão reais. O único dado de cartão aceito é um token simulado `tok_...`.

> **Status:** implementado na Fase 2 (autorizações, capturas, cancelamentos,
> consulta por referência, cenários mágicos e API de controle `/sim/admin`).
> O contrato formal está em [`psp-simulator-openapi.yaml`](psp-simulator-openapi.yaml)
> e é exercitado de ponta a ponta por `make e2e`. Webhooks continuam na Fase 3.
> O estado é **em memória**: reiniciar o processo apaga autorizações, chaves
> de idempotência, contadores e o log de requisições.

## Como escolher um cenário

O cenário pode ser selecionado por **valor** (em centavos) ou por **token de
cartão**. Isso permite testes legíveis sem precisar de configuração extra.

- Se o token for mágico, ele vence.
- Se apenas o valor for mágico, o valor define o cenário.
- Se ambos forem mágicos e divergirem, o token vence e o simulador registra um
  aviso no log.
- Valores/tokens desconhecidos usam o comportamento padrão: **aprovado**.

## Tabela de cenários mágicos

A resolução é por **sufixo do valor** (`amount_cents % 100`) ou por **token**
(o token vence quando ambos são mágicos e divergem):

| `amount_cents % 100` | Token | Cenário | Resposta síncrona |
| ---: | --- | --- | --- |
| `00` | `tok_approved` | Aprovado | `201` com status `AUTHORIZED` |
| `05` | `tok_declined_0002` | Recusado | `201` com status `DECLINED` e `decline_code: insufficient_funds` |
| `51` | `tok_timeout` | Timeout | A autorização é **registrada antes** do atraso (`PSP_TIMEOUT_DELAY_MS`); o cliente desiste por read timeout, mas a conciliação encontra a autorização |
| `52` | — | Intermitente | `500` nas primeiras `PSP_INTERMITTENT_FAILURES` chamadas (por referência), depois aprova — exercita o retry com a mesma chave |
| `77` | `tok_delayed_webhook`, `tok_duplicate_webhook` | Reservado à Fase 3 | Na Fase 2, aprova normalmente (`201 AUTHORIZED`) |
| — | `tok_timeout_lost` | Timeout perdido | **Nada é registrado**; após o atraso responde erro — a conciliação não encontra a autorização |
| — | `tok_error_500` | Erro 500 permanente | `500` em toda chamada |

Valores/tokens sem cenário mágico aprovam. Sugestão de uso:

```text
1000 / tok_approved          → caminho feliz
1005 / tok_declined_0002     → negação de negócio
1051 / tok_timeout           → timeout com autorização registrada (concilia)
1052 / tok_*                 → 500, 500, depois aprova (retry)
1000 / tok_timeout_lost      → timeout sem registro (conciliação não encontra)
1000 / tok_error_500         → 500 sempre (esgota retries)
1077 / qualquer token        → aprovado na Fase 2 (reservado p/ Fase 3)
```

## Contrato HTTP (Fase 2)

Contrato completo e versionado em
[`psp-simulator-openapi.yaml`](psp-simulator-openapi.yaml). Resumo:

| Método e rota | Uso |
| --- | --- |
| `POST /psp/v1/authorizations` | Autorizar (exige `Idempotency-Key`) |
| `GET /psp/v1/authorizations/{pspReference}` | Consultar pela referência do PSP |
| `GET /psp/v1/authorizations/by-reference/{reference}` | Consultar pela referência externa (id do pagamento) — usado na conciliação |
| `POST /psp/v1/authorizations/{pspReference}/captures` | Capturar (exige `Idempotency-Key`) |
| `POST /psp/v1/authorizations/{pspReference}/cancellations` | Cancelar (exige `Idempotency-Key`) |
| `GET /health` | Health check (`{"status":"UP"}`) |

### Autorizar

```http
POST /psp/v1/authorizations
Idempotency-Key: auth-<payment-id>
Content-Type: application/json

{
  "amount_cents": 1000,
  "currency": "BRL",
  "payment_token": "tok_approved",
  "reference": "<payment-id>",
  "description": "Pedido 1234"
}
```

Resposta `201` aprovada/recusada:

```json
{
  "psp_reference": "psp_...",
  "status": "AUTHORIZED",
  "amount_cents": 1000,
  "currency": "BRL",
  "reference": "<payment-id>",
  "decline_code": null,
  "created_at": "2026-12-14T18:00:00Z",
  "updated_at": "2026-12-14T18:00:00Z"
}
```

Recusa de negócio também é `201`, com `status: "DECLINED"` e
`decline_code: "insufficient_funds"`. Erros seguem Problem Details com
`code` estável (`psp_internal_error`, `invalid_idempotency_key`,
`idempotency_conflict`, `authorization_not_found`,
`invalid_authorization_state`, ...).

O simulador é idempotente por `(operação, Idempotency-Key)`: mesma chave +
mesmo corpo devolve a resposta original; mesma chave + corpo diferente é
`409`. Captura/cancelamento de autorização não `AUTHORIZED` é `409`;
referência inexistente é `404`.

### API de controle (`/sim/admin`, sem autenticação)

Publicada no Compose apenas em `127.0.0.1` — nunca exponha fora do loopback.

| Rota | Efeito |
| --- | --- |
| `GET /sim/admin/config` | Configuração efetiva (latência, taxa de erro, atraso de timeout, falhas intermitentes) |
| `GET /sim/admin/requests?reference=&limit=` | Requisições recebidas, mais recentes primeiro |
| `POST /sim/admin/latency` `{"latency_ms": N}` | Ajusta a latência global |
| `POST /sim/admin/failure-rate` `{"error_rate": 0.0..1.0}` | Liga a taxa de erro 500 aleatório |
| `POST /sim/admin/timeout-delay` `{"timeout_delay_ms": N}` | Ajusta o atraso dos cenários de timeout |
| `POST /sim/admin/intermittent-failures` `{"failures": N}` | Quantas chamadas falham no cenário `52` |
| `POST /sim/admin/reset` | Apaga autorizações, chaves, contadores e logs (HTTP 204) |

### Estornar (Fase 4)

`POST /psp/v1/authorizations/{pspReference}/refunds` — ainda não existe; entra
com refunds e ledger na Fase 4.

## Webhooks (Fase 3)

Quando um cenário gerar webhook, o simulador fará `POST` para a URL cadastrada
pelo `payments-api`, com:

- `X-PSP-Event-Id`: identificador do evento (repetido em duplicatas);
- `X-PSP-Event-Type`: ex. `payment.authorized`;
- `X-PSP-Signature`: HMAC-SHA256 do corpo usando o segredo do endpoint;
- corpo JSON com o evento.

Comportamentos:

- **Atrasado:** entrega depois de `PSP_WEBHOOK_DELAY_SECONDS` (padrão 10 s).
- **Duplicado:** entrega o mesmo `event_id` duas vezes, com o mesmo corpo.
- **Falha:** endpoints que respondem 5xx são retentados com backoff pelo lado
  do `payments-api`, não pelo simulador (o simulador apenas entrega).

## Configuração

| Variável | Efeito | Padrão |
| --- | --- | --- |
| `PSP_LATENCY_MS` | Latência artificial em todas as respostas | `0` |
| `PSP_ERROR_RATE` | Fração de respostas 500 aleatórias (0.0–1.0) | `0.0` |
| `PSP_TIMEOUT_DELAY_MS` | Atraso dos cenários de timeout (maior que o read timeout do payments-api, 2s) | `3000` |
| `PSP_INTERMITTENT_FAILURES` | Quantidade de 500 antes de aprovar no cenário `52` | `2` |
| `PSP_WEBHOOK_DELAY_SECONDS` | Atraso do webhook do cenário atrasado (Fase 3) | `10` |

Os valores podem ser alterados em runtime pela API de controle `/sim/admin`.

## Determinismo

O simulador deve ser **determinístico** para os cenários mágicos: o mesmo
valor/token produz o mesmo resultado. Aleatoriedade só é permitida quando
explicitamente ligada por configuração (`PSP_ERROR_RATE`) e os testes que a
usam devem fixar a seed ou o comportamento esperado.

## Fora de escopo

- Dados reais de cartão, PAN, CVV ou validação de bandeira.
- Adquirente, criptografia de PIN, 3-D Secure real.
- PIX e boleto (Fase 5).
- Persistência durável: o estado vive em memória e some no restart. Para o
  estudo da Fase 2 isso é suficiente — os testes determinísticos cobrem o
  comportamento; persistir o simulador não ensina nada sobre a API.
