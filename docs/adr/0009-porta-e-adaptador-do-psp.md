# ADR-0009 — Porta e adaptador HTTP do PSP (anti-corruption)

- **Status:** Aceita
- **Data:** 2026-12-14

## Contexto

A Fase 2 integra o `payments-api` ao PSP externo (no ambiente local, o
`psp-simulator`) por HTTP síncrono. O PSP é não confiável: atrasa, devolve 5xx,
recusa por regra de negócio e pode ter processado uma requisição cujo resultado
nunca chegou (timeout de leitura). O domínio de pagamentos não pode conhecer
JSON, códigos HTTP ou exceções do cliente HTTP, e trocar o PSP no futuro não
pode obrigar a reescrever os casos de uso.

## Decisão

- Existe uma **porta** `PspGateway` no pacote de aplicação do módulo
  (`payments.application.psp`), com tipos próprios da aplicação:
  comandos (`PspAuthorizationCommand`, `PspCaptureCommand`,
  `PspCancelCommand`), resultado (`PspCallResult` com `Outcome` =
  `RESOLVED`/`REJECTED`/`UNAVAILABLE`/`UNKNOWN`) e consulta
  (`PspLookupResult`/`PspAuthorizationSnapshot`). Nenhum DTO do PSP aparece
  nas assinaturas da porta nem no domínio.
- A implementação é um **adaptador HTTP isolado** em
  `payments.infrastructure.psp`: `PspApiClient` (RestClient com DTOs JSON do
  PSP) e `PspHttpGateway` (resiliência, tradução de exceções e métricas).
  Somente o adaptador conhece HTTP, status codes e o formato do provedor.
- O domínio guarda apenas o essencial já previsto no modelo: `psp_reference`,
  `decline_code` e `last_psp_error` (códigos estáveis traduzidos pelo
  adaptador, ex.: `psp_timeout`, `circuit_open`).
- A **referência externa** de uma autorização no PSP é o próprio id do
  pagamento. É ela que a conciliação usa para localizar o que o PSP registrou
  (`GET /psp/v1/authorizations/by-reference/{id}`), sem criar nova cobrança.
- As chaves de idempotência enviadas ao PSP são derivadas do pagamento e
  estáveis entre retries: `auth-{paymentId}`, `capture-{paymentId}` e
  `cancel-{paymentId}`. Retry nunca muda a chave, logo nunca pode duplicar a
  cobrança no PSP.
- Somente o módulo `payments` fala com o PSP (ADR-0003). Futuros `refunds`
  passarão pelo serviço público de `payments`, nunca pelo adaptador.

## Consequências

- Os casos de uso são testáveis com um `PspGateway` falso e o adaptador é
  testado isoladamente contra um servidor HTTP controlado (WireMock).
- A política de resiliência (ADR-0010) vive no adaptador; o serviço de
  aplicação só decide o que cada `Outcome` significa para o pagamento:
  aplicado, rejeitado (422), indisponível comprovado (FAILED/503) ou
  desconhecido (permanece PENDING/AUTHORIZED conciliável).
- Trocar o provedor significa trocar o adaptador e os DTOs; domínio e banco
  não mudam.
- O custo é uma camada de tradução a mais e a necessidade de manter o
  contrato em `docs/psp-simulator-openapi.yaml` em sincronia com o simulador.

## Alternativas consideradas

- **Cliente HTTP direto no serviço de aplicação:** menos código, mas vaza
  DTOs, códigos HTTP e exceções do provedor para o núcleo e torna o retry
  incapaz de provar que não duplicou a cobrança.
- **Cliente HTTP no domínio:** acopla o modelo a infraestrutura e HTTP,
  contrariando o desenho hexagonal já adotado nos pacotes.
- **Assíncrono desde já (evento + webhook):** é a Fase 3. Na Fase 2 a borda
  com o PSP é síncrona por decisão de escopo; o resultado desconhecido é
  tratado com conciliação síncrona pelo admin.
