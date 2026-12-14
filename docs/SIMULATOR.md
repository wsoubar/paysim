# Simulador de PSP

## Objetivo

O `psp-simulator` representa o provedor externo de pagamentos. Ele existe para
que o `payments-api` seja exercitado contra um serviço **não confiável de
propósito**: lento, instável, duplicado e sujeito a erros.

Ele não processa dinheiro real, não fala com bandeiras e não aceita dados de
cartão reais. O único dado de cartão aceito é um token simulado `tok_...`.

> **Status na Fase 0:** apenas o esqueleto Spring Boot com `GET /health`.
> Os cenários e endpoints descritos abaixo entram nas Fases 2 e 3.

## Como escolher um cenário

O cenário pode ser selecionado por **valor** (em centavos) ou por **token de
cartão**. Isso permite testes legíveis sem precisar de configuração extra.

- Se o token for mágico, ele vence.
- Se apenas o valor for mágico, o valor define o cenário.
- Se ambos forem mágicos e divergirem, o token vence e o simulador registra um
  aviso no log.
- Valores/tokens desconhecidos usam o comportamento padrão: **aprovado**.

## Tabela de cenários mágicos

| Valor (centavos) | Token | Cenário | Resposta síncrona | Webhook (Fase 3) |
| ---: | --- | --- | --- | --- |
| `1000` | `tok_approved` | Aprovado | `201` com status `AUTHORIZED` | `payment.authorized` normal |
| `2000` | `tok_declined` | Negado | `201` com status `DECLINED` e `decline_code` | `payment.declined` normal |
| `3000` | `tok_timeout` | Timeout | Não responde antes do timeout do cliente (sleep configurável) | Nenhum |
| `4000` | `tok_error_500` | Erro interno | `500` com corpo de erro do PSP | Nenhum |
| `5000` | `tok_delayed_webhook` | Aprovado com webhook atrasado | `201` com status `AUTHORIZED` | Mesmo evento após atraso configurável (padrão 10 s) |
| `6000` | `tok_duplicate_webhook` | Aprovado com webhook duplicado | `201` com status `AUTHORIZED` | Mesmo `event_id` entregue duas vezes |

Sugestão de uso nos testes:

```text
valor 1000 / tok_approved          → caminho feliz
valor 2000 / tok_declined          → negação de negócio
valor 3000 / tok_timeout           → timeout de rede
valor 4000 / tok_error_500         → erro 5xx do provedor
valor 5000 / tok_delayed_webhook   → evento fora de ordem/atrasado
valor 6000 / tok_duplicate_webhook → duplicidade de entrega
```

## Contrato HTTP (esboço — Fase 2)

### Criar cobrança

```http
POST /v1/charges
Content-Type: application/json

{
  "amount_cents": 1000,
  "currency": "BRL",
  "card_token": "tok_approved",
  "reference": "payment-uuid"
}
```

Resposta aprovada:

```json
{
  "psp_reference": "psp_...",
  "status": "AUTHORIZED",
  "amount_cents": 1000,
  "currency": "BRL"
}
```

Resposta negada:

```json
{
  "psp_reference": "psp_...",
  "status": "DECLINED",
  "decline_code": "insufficient_funds"
}
```

### Consultar cobrança

```http
GET /v1/charges/{psp_reference}
```

### Capturar

```http
POST /v1/charges/{psp_reference}/capture
```

### Estornar (Fase 4)

```http
POST /v1/charges/{psp_reference}/refunds
```

Os contratos definitivos serão congelados na Fase 2, com testes de contrato e
ADR se houver decisão relevante.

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

## Configuração (esboço)

| Variável | Efeito | Padrão |
| --- | --- | --- |
| `PSP_LATENCY_MS` | Latência artificial em todas as respostas | `0` |
| `PSP_TIMEOUT_SECONDS` | Tempo de espera antes de não responder no cenário timeout | `30` |
| `PSP_WEBHOOK_DELAY_SECONDS` | Atraso do webhook do cenário atrasado | `10` |
| `PSP_ERROR_RATE` | Fração de respostas 500 aleatórias (0.0–1.0) | `0` |

## Determinismo

O simulador deve ser **determinístico** para os cenários mágicos: o mesmo
valor/token produz o mesmo resultado. Aleatoriedade só é permitida quando
explicitamente ligada por configuração (`PSP_ERROR_RATE`) e os testes que a
usam devem fixar a seed ou o comportamento esperado.

## Fora de escopo

- Dados reais de cartão, PAN, CVV ou validação de bandeira.
- Adquirente, criptografia de PIN, 3-D Secure real.
- PIX e boleto (Fase 5).
- Persistência durável de cobranças antes da Fase 2; a decisão (memória vs.
  banco) será registrada em ADR.
