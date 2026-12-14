# ADRs — Architecture Decision Records

Toda decisão relevante do projeto é registrada aqui. Uma ADR aceita é
imutável: quando a decisão muda, cria-se uma nova ADR que substitui a anterior
e referencia o número antigo.

## Índice

| ADR | Título | Status |
| --- | --- | --- |
| [0001](0001-monolito-modular-e-simulador-separado.md) | Monólito modular e simulador de PSP separado | Aceita |
| [0002](0002-stack-e-versoes.md) | Stack e versões da fundação | Aceita |
| [0003](0003-propriedade-de-dados-e-dependencias.md) | Propriedade de dados e dependências entre módulos | Aceita |

## Formato

```markdown
# ADR-NNNN — Título

- **Status:** Proposta | Aceita | Substituída por ADR-XXXX | Rejeitada
- **Data:** AAAA-MM-DD
- **Contexto:**

## Contexto

Qual problema ou força está em jogo? Quais restrições existem?

## Decisão

O que foi decidido, de forma objetiva.

## Consequências

O que fica mais fácil, o que fica mais difícil e quais dívidas/limitações
passam a existir.

## Alternativas consideradas

Quais opções foram avaliadas e por que não foram escolhidas.
```
