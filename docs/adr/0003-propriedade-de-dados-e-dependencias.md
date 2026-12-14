# ADR-0003 — Propriedade de dados e dependências entre módulos

- **Status:** Aceita
- **Data:** 2026-12-14

## Contexto

No monólito modular, vários módulos compartilham o mesmo banco. Sem regras
claras, é fácil criar acoplamento por SQL (joins entre módulos, leitura direta
de tabelas alheias) e perder a fronteira que justifica a modularização.

Há duas opções principais: um schema por módulo ou um schema único com
propriedade lógica. O projeto precisa de algo simples de operar e fácil de
estudar, sem esconder o problema de ownership.

## Decisão

1. Um único banco PostgreSQL e um único schema (`public`) na fundação.
2. Cada módulo é **dono lógico** de um conjunto de tabelas, identificado por
   prefixo: `merchant_`, `payment_`, `refund_`, `ledger_`, `webhook_`,
   `outbox_`, `idempotency_`.
3. Cada módulo escreve apenas nas suas tabelas. Leituras de dados de outro
   módulo passam por um serviço público de aplicação, nunca por repositório ou
   SQL direto.
4. **Proibido `JOIN` entre tabelas de módulos diferentes.** Quando um caso de
   uso precisa combinar dados, ele orquestra chamadas ou mantém um read model
   próprio.
5. Migrações Flyway ficam em um único stream versionado, com o módulo no nome
   do arquivo (ex.: `V2__payments_create_payment.sql`). A migração baseline da
   Fase 0 não cria tabelas de domínio.
6. As regras são documentadas nos `package-info.java` e em
   `docs/ARCHITECTURE.md`; serão verificadas com ArchUnit quando houver código
   suficiente.

## Consequências

**Positivas**

- Operação simples: um banco, um volume, uma conexão.
- Ownership explícito sem exigir múltiplos schemas/usuários no início.
- Fronteiras testáveis e evolutivas para schemas ou serviços separados.

**Negativas / riscos**

- A separação depende de disciplina e revisão até o ArchUnit entrar.
- Prefixos não impedem joins acidentais; é preciso vigilância.
- Um único schema dificulta permissões por módulo no banco.

## Alternativas consideradas

- **Um schema por módulo:** melhor isolamento físico, mas adiciona
  complexidade de migrações, permissões e configuração de conexão sem ganho
  imediato para o estudo.
- **Um banco por módulo:** isola de verdade, mas antecipa o custo de
  microserviços e transações distribuídas.
- **Sem regra de ownership:** rejeitado; destruiria o objetivo de estudar
  monólito modular.
