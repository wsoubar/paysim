# Proposta de contrato de webhooks — Fase 3B

Este documento descreve decisões propostas para a implementação da 3B. A
integração e o cadastro ainda serão implementados e validados.

Webhooks são at-least-once. O recebedor valida assinatura e deduplica pelo
identificador do evento. Eventos atrasados podem chegar após eventos novos.
Todos os timestamps são UTC.

## Entrada do PSP

Endpoint futuro: `POST /v1/webhooks/psp`. Envelope JSON:

```json
{
  "event_id": "UUID",
  "event_type": "payment.authorized",
  "occurred_at": "2026-12-15T12:00:00Z",
  "schema_version": 1,
  "data": {
    "payment_id": "UUID",
    "psp_reference": "psp_simulated_123",
    "status": "AUTHORIZED",
    "amount_cents": 2000,
    "currency": "BRL"
  }
}
```

Tipos: `payment.authorized`, `payment.declined`, `payment.captured` e
`payment.canceled`. O pagamento e a referência devem corresponder ao PSP;
evento desconhecido ou versão incompatível é rejeitado sem efeito. Usar apenas
tokens simulados `tok_...`; nunca incluir dados de cartão.

Cabeçalhos `X-PSP-Timestamp` (epoch seconds) e `X-PSP-Signature` (`v1=` +
HMAC-SHA256 hexadecimal minúsculo). Assinar os bytes exatos recebidos:
`HMAC(secret, timestamp + "." + raw_body)`. Comparar em tempo constante e
aceitar desvio máximo de 300 segundos. Segredo via `PSP_WEBHOOK_SECRET`, fora
do repositório.

Persistir `event_id` com unicidade na mesma transação do efeito local antes
do ACK. Duplicata válida recebe 200
sem repetir transição. Só responder 2xx após processamento/enfileiramento
durável; falha transitória retorna 5xx. Evento atrasado conflitante é marcado
processado sem regredir estado.

## Saída para comerciantes

O corpo reutiliza o envelope de [`EVENTS.md`](EVENTS.md), mantendo `event_id`,
`event_type`, `occurred_at`, `schema_version` e `data`. Notificar
`payment.authorized`, `payment.declined`, `payment.failed`, `payment.captured`
e `payment.canceled`. `payment.authorization_requested` é comando interno.

Enviar `Content-Type: application/json`, `X-Webhook-Id: <event_id>`,
`X-Webhook-Timestamp: <epoch-seconds>` e `X-Webhook-Signature: v1=<hex>`.
Assinar `timestamp + "." + raw_body` em HMAC-SHA256, usando segredo exclusivo
do endpoint. Comerciante valida assinatura em tempo constante e deduplica pelo
ID. Respostas 2xx confirmam entrega.

Cadastro futuro: `POST` e `GET /v1/webhook-endpoints`, autenticados com Bearer
do comerciante; comerciante vem do principal, nunca do body. O filtro atual
protege apenas `/v1/payments/**` e terá de ser estendido. POST recebe URL e
tipos inscritos; gera segredo mostrado uma vez. GET nunca retorna segredo.
Persistir segredo cifrado com AES-GCM e chave externa
(`WEBHOOK_ENCRYPTION_KEY`), pois hash não permite assinar entregas. Não fazer
requisição à URL no cadastro.

HTTPS fora do perfil local; HTTP/localhost permitido no simulador local. Em
implantações públicas, bloquear loopback, link-local e redes privadas, validar
DNS, não seguir redirects e revalidar destino para reduzir SSRF.

## Retentativas e limites

Backoff exponencial com jitter, máximo e timeout configuráveis:
`WEBHOOK_RETRY_MAX_ATTEMPTS`, `WEBHOOK_RETRY_INITIAL_BACKOFF`,
`WEBHOOK_RETRY_MAX_BACKOFF` e `WEBHOOK_TIMEOUT`. Tentativas mantêm o mesmo ID.
Após esgotar, manter registro para reprocessamento administrativo sem bloquear
outros eventos. Não há ordem global garantida.

Valores numéricos iniciais e endpoint administrativo de reprocessamento ficam
para a implementação da 3B. Rate limiting, rotação automatizada e controles de
produção são escopo da Fase 7. Nenhum payload/log inclui cartão, CVV, API key
ou segredo HMAC.
