# ADR-0004 — Dinheiro em centavos e limite de valor

- **Status:** Aceita
- **Data:** 2026-12-14

## Contexto

O sistema precisa representar valores monetários sem ambiguidade, arredondamento
acidental ou dependência de ponto flutuante. A Fase 1 aceita apenas BRL e
pagamentos via cartão tokenizado.

## Decisão

- Todo valor é armazenado e trafegado como **inteiro de centavos** (`BIGINT`,
  `long`), nunca `double`, `float` ou `BigDecimal` na borda.
- O campo público é `amount_cents`.
- A moeda é um enum persistido como `VARCHAR(3)`; nesta fase existe apenas
  `BRL`.
- O valor máximo aceito é **1.000.000.000 centavos** (R$ 10.000.000,00). O
  limite é validado na aplicação (`@Max`) e no banco
  (`ck_payment_amount_max`).
- Valores menores ou iguais a zero são rejeitados pela aplicação e pelo banco
  (`ck_payment_amount_positive`).
- Datas usam `Instant` e `timestamptz` em UTC; IDs usam `UUID`.

## Consequências

- Cálculos são exatos e independentes de locale.
- Valores acima do limite exigem nova decisão de produto e migração.
- A conversão para exibição (reais) é responsabilidade do cliente.
- A ausência de `BigDecimal` impede erros de escala e arredondamento.

## Alternativas consideradas

- **`NUMERIC`/`BigDecimal`:** mais flexível para múltiplas moedas e juros, mas
  carrega escala e arredondamento para o domínio sem necessidade nesta fase.
- **`double`:** rejeitado por perda de precisão.
- **Valor em reais com casas decimais:** rejeitado por ambiguidade de
  arredondamento e por contrariar a convenção do projeto.
