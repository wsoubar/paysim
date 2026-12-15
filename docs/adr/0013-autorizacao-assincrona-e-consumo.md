# ADR-0013 — Autorização assíncrona e consumo idempotente

- **Status:** Aceita
- **Data:** 2026-12-15

## Contexto

A Fase 3A desloca a autorização para um consumidor de eventos. O cliente
precisa receber uma resposta idempotente antes da chamada ao PSP e os
consumidores precisam tolerar falhas e mensagens duplicadas.

## Decisão

- A criação retorna `202` e grava pagamento, histórico, resposta idempotente
  e comando no outbox na mesma transação. Replays de respostas anteriores
  preservam o status e o corpo armazenados. Esta decisão atualiza a
  transação de criação descrita na ADR-0005.
- O relay envia o comando ao Redpanda com a chave do pagamento. O worker
  chama o PSP fora de transação usando `auth-{paymentId}` e grava o
  resultado, evento de saída e marcador `(consumer, event_id)` na mesma
  transação quando o resultado é conclusivo.
- Resultados desconhecidos continuam `PENDING` e não recebem marcador.
  O consumidor usa até duas retentativas por padrão e envia falhas
  esgotadas à DLT. O offset avança após o processamento ou após confirmação
  da publicação na DLT. Envelopes inválidos seguem diretamente para a DLT.
- Uma varredura consulta o PSP para pagamentos pendentes antigos. A
  conciliação revalida a versão local antes de aplicar o resultado.

## Consequências

O cliente consulta o recurso para acompanhar a autorização. A entrega é
pelo menos uma vez, com deduplicação do efeito local e chave estável no PSP.
Resultados incertos podem exigir conciliação e a DLT requer inspeção.

## Alternativas consideradas

- **Manter autorização síncrona:** simplifica o retorno ao cliente, mas
  mantém a latência do PSP na criação.
- **Publicar diretamente no broker:** adiciona uma janela de perda entre
  o commit do pagamento e a publicação.
- **Confiar somente no offset:** uma falha após o efeito e antes do commit
  do offset pode repetir o processamento.
