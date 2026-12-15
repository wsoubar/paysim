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
| [0004](0004-dinheiro-em-centavos.md) | Dinheiro em centavos e limite de valor | Aceita |
| [0005](0005-idempotencia-da-criacao.md) | Idempotência da criação de pagamentos | Aceita |
| [0006](0006-maquina-de-estados-e-historico.md) | Máquina de estados, histórico e lock otimista | Aceita |
| [0007](0007-autenticacao-por-api-key.md) | Autenticação por API key de comerciante e bootstrap admin | Aceita |
| [0008](0008-integridade-sem-fk-entre-modulos.md) | Integridade referencial sem FK entre módulos | Aceita |
| [0009](0009-porta-e-adaptador-do-psp.md) | Porta `PspGateway` e adaptador HTTP anti-corruption do PSP | Aceita |
| [0010](0010-politica-de-resiliencia-do-psp.md) | Política de resiliência: timeouts, retry, circuit breaker e classificação do resultado | Aceita |
| [0011](0011-broker-redpanda-single-node.md) | Broker de eventos: Redpanda single-node com Spring Kafka | Aceita |
| [0012](0012-cancelamento-de-autorizacao-pendente.md) | Cancelamento aguarda resolução da autorização assíncrona | Aceita |
| [0013](0013-autorizacao-assincrona-e-consumo.md) | Autorização assíncrona e consumo idempotente | Aceita |
| [0014](0014-contrato-de-webhooks.md) | Contrato de webhooks de entrada e saída | Proposta |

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
