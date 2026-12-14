# ADR-0006 — Máquina de estados, histórico e lock otimista

- **Status:** Aceita
- **Data:** 2026-12-14

## Contexto

O estado do pagamento não pode ser alterado por qualquer camada. A Fase 1
exercita a máquina de estados sem PSP real; ainda assim, as regras precisam
estar no domínio e ser testáveis isoladamente.

## Decisão

### Transições da Fase 1

```text
PENDING    -> AUTHORIZED | DECLINED | FAILED | CANCELED
AUTHORIZED -> CAPTURED | CANCELED
CAPTURED   -> SETTLED | REFUNDED
```

- `SETTLED`, `DECLINED`, `FAILED`, `REFUNDED` e `CANCELED` são terminais nesta
  fase.
- `SETTLED -> REFUNDED` **não** existe na Fase 1. Estornos após a liquidação
  entram na Fase 4; se forem necessários, uma nova ADR ajusta a máquina.
- A mudança de estado passa exclusivamente por `Payment.transitionTo(...)`.
  Nenhum setter de status é exposto.
- Transição inválida lança `InvalidPaymentTransitionException`, exceção de
  domínio que não conhece HTTP. A borda a traduz para `409 invalid_transition`.
- A tentativa inválida não altera o estado nem `updated_at`.

### Histórico

- Cada mudança é registrada em `payment_status_history` de forma append-only,
  com `payment_id`, `from_status`, `to_status`, `reason` e `occurred_at`.
- A criação também é registrada: `from_status = NULL`, `to_status = PENDING`,
  `reason = payment_created`.
- As colunas usam `from_status`/`to_status` porque `from` e `to` são palavras
  reservadas no SQL.
- O histórico faz parte da mesma transação da mudança de estado.

### Lock otimista

- `payment` tem `@Version` mapeado para `version BIGINT`.
- Uma atualização concorrente conflitante lança
  `OptimisticLockingFailureException`, traduzida para
  `409 concurrent_modification`.
- O comando administrativo de transição é uma **simulação temporária da Fase
  1**, exposto apenas em `/v1/admin/payments/{id}/transitions` e protegido pela
  chave de admin. Será removido na Fase 2, quando o resultado do PSP decidir o
  estado.

## Consequências

- As regras são testadas por uma matriz parametrizada com todas as 64
  combinações de origem/destino (válidas e inválidas).
- O histórico permite auditar a evolução sem alterar o passado.
- O endpoint administrativo não é uma API de produto; não deve ser usado por
  comerciantes.
- Requisições concorrentes de transição podem falhar com `409`; o cliente deve
  reler o recurso antes de tentar de novo.

## Alternativas consideradas

- **Máquina de estados no controller:** rejeitado por duplicar regra e permitir
  bypass.
- **Status como texto livre:** rejeitado por não impedir estados inválidos.
- **Lock pessimista em todas as leituras:** desnecessário para o volume desta
  fase e reduz concorrência.
- **Endpoints individuais (`/authorize`, `/capture`):** mais verbosos e ainda
  simulados; um único comando administrativo deixa claro o caráter temporário.
