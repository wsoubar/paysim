# ADR-0012 — Cancelamento aguarda resolução da autorização assíncrona

- **Status:** Aceita
- **Data:** 2026-12-15
- **Contexto:** A criação de pagamento retorna `202` e o worker chama o PSP
  fora de transação. Durante essa chamada, o pagamento continua `PENDING` e
  ainda pode não ter `psp_reference`. Cancelá-lo localmente nessa janela
  permite que o PSP autorize enquanto o banco permanece `CANCELED`; um timeout
  de autorização também não prova que o PSP não processou a tentativa.

## Contexto

O cancelamento local de `PENDING` sem referência foi válido no fluxo síncrono
anterior. No fluxo assíncrono, o worker pode ter iniciado a autorização antes
de um cancelamento concorrente. A chamada externa não pode manter uma
transação ou lock de banco aberto. Se a API gravar `CANCELED` enquanto o PSP
processa a autorização, a resposta posterior pode ser ignorada localmente,
deixando a autorização ativa no PSP.

## Decisão

- Cancelar `PENDING` sem `psp_reference` não muda o estado e responde
  `409 authorization_in_progress`.
- A tentativa libera a reserva `Idempotency-Key`; o comerciante pode repetir
  a mesma chave depois que worker ou conciliação resolver a autorização.
- O cancelamento ao PSP só ocorre quando existe a referência, preservando a
  chamada externa fora de transação.
- Resultado de autorização desconhecido continua `PENDING` até worker ou
  conciliação determinar o estado. O fluxo não emite `payment.canceled` antes
  de confirmação local efetiva.

## Consequências

Uma solicitação de cancelamento não pode concluir enquanto o pagamento ainda
aguarda autorização ou conciliação. Isso impede a divergência entre PSP e
banco sem uma migração, uma trava distribuída ou uma transação sobre rede. A
chave original pode ser repetida após a resolução. Um pedido pendente sem
registro no PSP continua não cancelável até uma decisão futura de domínio; o
endpoint administrativo de conciliação permanece a forma de determinar o
resultado desconhecido.

## Alternativas consideradas

- **Manter cancelamento local:** rejeitada porque concorre com uma autorização
  já em voo e pode deixar uma autorização ativa no PSP.
- **Guardar intenção de cancelamento e compensar depois:** rejeitada nesta
  etapa por exigir estado persistido adicional e tratamento de recuperação
  entre autorização, compensação e reentrega.
- **Manter transação/lock enquanto consulta o PSP:** rejeitada porque aumenta
  a duração de transações e não torna atômica a chamada externa.
