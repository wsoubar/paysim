# ADR-0014 — Contrato de webhooks de entrada e saída

- **Status:** Proposta
- **Data:** 2026-12-15

## Contexto

A Fase 3B precisa receber notificações do PSP e entregar mudanças de pagamento
aos comerciantes com tolerância a duplicidade, atraso e indisponibilidade. A
Fase 3A já usa envelope versionado e entrega at-least-once.

## Decisão

- Ingresso: `POST /v1/webhooks/psp`, sem API key. O PSP assina bytes exatos do
  corpo por HMAC-SHA256. `X-PSP-Timestamp` (epoch seconds) e
  `X-PSP-Signature` (`v1=` + hex minúsculo); mensagem assinada:
  `<timestamp>.<raw-body>`. Comparação em tempo constante; janela de 300s.
- Persistir `event_id` em inbox com unicidade na mesma transação do efeito
  local. Validar pagamento, referência PSP e os dados aplicáveis ao evento;
  duplicata válida recebe 2xx sem repetir efeito. Só responder 2xx após
  commit durável. Evento atrasado não pode regredir estado.
- Saída: publicar envelope 1:1 compatível com `docs/EVENTS.md`, com ID estável
  e HMAC-SHA256 por endpoint. Segredo aleatório exclusivo, recuperável para
  assinatura; armazenar cifrado com AES-GCM e chave externa configurada
  (`WEBHOOK_ENCRYPTION_KEY`), nunca somente hash. Mostrar segredo só na criação
  ou rotação; GET redige segredo.
- Cadastro autenticado por comerciante em `/v1/webhook-endpoints`; o escopo
  vem do principal, nunca do corpo. A implementação deve estender o filtro
  atual, que hoje protege somente `/v1/payments/**`. URL HTTPS em implantação;
  HTTP/localhost permitido no perfil local. Não consultar URL no cadastro.
- Retentativas de saída usam timeout, backoff exponencial com jitter e máximo
  configuráveis. Após esgotar, manter evento para reprocessamento; entrega é
  pelo menos uma vez. `2xx` conclui; demais respostas e erro de transporte
  permitem retry. Desabilitar redirects e bloquear destinos privados fora do
  perfil local para reduzir SSRF.
- Payload não inclui cartão, CVV, API key ou segredo. Eventos desconhecidos ou
  schema incompatível são rejeitados sem efeito.

## Consequências

Consumidores deduplicam por `event_id` e toleram atraso/reordenação. Segredo
recuperável exige criptografia e chave operacional. Controles completos contra
SSRF, rotação automatizada, rate limit e DLQ operacional ficam para Fase 7.

## Alternativas consideradas

- HMAC sem timestamp deixa replay sem limite; a janela temporal reduz esse risco.
- Entrega exatamente uma vez não é garantível sobre HTTP diante de falha entre
  o efeito do cliente e a resposta; adota-se at-least-once.
