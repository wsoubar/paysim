# ADR-0008 — Integridade referencial sem FK entre módulos

- **Status:** Aceita
- **Data:** 2026-12-14

## Contexto

O ADR-0003 define banco único, schema `public`, tabelas com prefixo por módulo e
proíbe `JOIN` entre módulos. `payment.merchant_id` referencia um comerciante,
mas `payments` não deve depender fisicamente do schema de `merchants`.

## Decisão

- `payment.merchant_id` é uma **referência lógica**, sem foreign key para
  `merchant.id`.
- Existe índice em `merchant_id` (e em `(merchant_id, created_at)`), pois as
  consultas são sempre escopadas por comerciante.
- A integridade é garantida por:
  1. o `merchant_id` vir do principal autenticado, nunca do cliente;
  2. o comerciante autenticado existir e estar ativo no momento da criação;
  3. o comerciante nunca ser deletado, apenas desativado.
- A mesma regra vale para `payment_status_history.payment_id` e para
  `payment_idempotency_key.merchant_id`: são referências do mesmo módulo ou de
  módulo distinto sem FK física.

## Consequências

- Os módulos podem evoluir e migrar de schema sem coordenar constraints.
- Um bug de aplicação poderia, em tese, criar um pagamento órfão; os testes de
  isolamento e a origem do `merchant_id` mitigam isso.
- Não há `ON DELETE CASCADE`; remoção de comerciante não é uma operação
  suportada.
- Consultas que precisam de dados de dois módulos devem orquestrar serviços ou
  projetar um read model, nunca fazer `JOIN` entre tabelas de módulos
  diferentes.

## Alternativas consideradas

- **FK com `ON DELETE RESTRICT`:** garantiria integridade no banco, mas cria
  acoplamento físico e de ordem de migração entre módulos, contrariando o
  ADR-0003.
- **FK sem ação:** mesmo acoplamento, com risco de bloqueio operacional.
- **Sem índice em `merchant_id`:** inviabilizaria listagens paginadas eficientes
  por comerciante.
