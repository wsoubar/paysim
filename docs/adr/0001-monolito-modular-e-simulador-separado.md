# ADR-0001 — Monólito modular e simulador de PSP separado

- **Status:** Aceita
- **Data:** 2026-12-14

## Contexto

O objetivo é estudar arquitetura de pagamentos com complexidade controlada.
Microserviços desde o início adicionariam rede, consistência distribuída,
observabilidade e operação antes de o domínio estar entendido. Por outro lado,
um único processo sem fronteiras internas dificultaria estudar ownership de
dados, dependências e evolução para serviços.

O provedor externo precisa ser instável de propósito (timeout, erro, webhook
duplicado), mas não deve contaminar o código de produção da API.

## Decisão

1. O `payments-api` é um **monólito modular**: um único deployable, com
   módulos de negócio bem delimitados (`payments`, `merchants`, `ledger`,
   `refunds`, `webhooks`, `shared`) e regras explícitas de dependência.
2. O `psp-simulator` é um **serviço separado**, com seu próprio processo,
   container e contrato HTTP.
3. A comunicação entre módulos do `payments-api` é síncrona em processo nesta
   fase e passa a usar eventos/outbox a partir da Fase 3. Não há chamada de
   rede entre módulos internos.
4. As fronteiras são garantidas por convenção, documentação e revisão nesta
   fase; ArchUnit será adicionado quando houver código suficiente.

## Consequências

**Positivas**

- Transações locais simples para pagamento + outbox.
- Um único banco e uma única stack de build para o núcleo.
- O simulador pode falhar, atrasar e duplicar sem afetar o desenho interno.
- As fronteiras ficam explícitas e podem virar serviços no futuro.

**Negativas / riscos**

- Fronteiras podem ser violadas sem ferramenta automatizada no início.
- Um único deployable significa que uma falha derruba todos os módulos.
- O simulador separado adiciona um segundo build/container para manter.

## Alternativas consideradas

- **Microserviços desde o início:** rejeitado por custo operacional e por
  desviar o foco do estudo de domínio/consistência.
- **Monólito sem módulos:** rejeitado por não permitir estudar ownership e
  dependências.
- **PSP fake em processo:** rejeitado por não exercitar rede, timeout e
  webhooks de forma realista.
