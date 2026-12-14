# ADR-0007 — Autenticação por API key de comerciante e bootstrap admin

- **Status:** Aceita
- **Data:** 2026-12-14

## Contexto

Cada pagamento pertence a um comerciante e um comerciante nunca pode enxergar
dados de outro. A Fase 1 precisa de autenticação básica, mas o endurecimento
(rate limit, auditoria, rotação de segredos) pertence à Fase 7. A antecipação
foi uma decisão explícita do projeto.

## Decisão

### API key do comerciante

- A chave é aleatória com 256 bits de entropia, prefixo `sk_sim_`, gerada no
  bootstrap.
- Apenas o hash SHA-256 é persistido em `merchant.api_key_hash`, com índice
  único. Como a chave é aleatória e de alta entropia, um algoritmo lento de
  senha não é necessário.
- A chave em texto puro aparece **uma única vez**, na resposta de criação.
- A autenticação usa `Authorization: Bearer <api_key>`.
- Um filtro leve (`MerchantAuthenticationFilter`) autentica apenas
  `/v1/payments/**`, verifica se o comerciante está ativo e publica um
  `MerchantPrincipal` na requisição.
- O `merchant_id` usado para criar/consultar/listar vem sempre do principal,
  nunca do body ou de um parâmetro do cliente.
- Inexistência de pagamento de outro comerciante retorna `404`, não `403`,
  para não revelar a existência do recurso.

### Bootstrap administrativo

- `POST /v1/admin/merchants` cria comerciantes.
- É protegido por uma chave operacional vinda de `PAYSIM_ADMIN_API_KEY`,
  comparada em tempo constante.
- Se a chave não estiver configurada, os endpoints administrativos respondem
  `401` (fail closed).
- O mesmo filtro protege o endpoint temporário de transições da Fase 1.

### Escopo

- Não há Spring Security nesta fase; os filtros são deliberadamente simples e
  cobrem somente autenticação e isolamento.
- A Fase 7 permanece responsável por rate limiting, auditoria de operações,
  gestão/rotação de segredos, security headers e revisão de logs.

## Consequências

- O isolamento é aplicado em um único ponto (filtro + consultas escopadas) e
  testado com dois comerciantes.
- A chave não pode ser recuperada; perda exige novo bootstrap.
- Não há revogação individual pela API nesta fase; a desativação do comerciante
  (`active = false`) invalida o acesso.
- A chave de admin é um segredo de ambiente e não é versionada.

## Alternativas consideradas

- **Spring Security agora:** mais poderoso, porém anteciparia escopo da Fase 7 e
  adicionaria configuração sem necessidade para o estudo atual.
- **JWT:** exigiria emissão, expiração e rotação, sem ganho nesta fase.
- **bcrypt/Argon2 para a API key:** desnecessário para chave aleatória de 256
  bits e prejudicaria a autenticação síncrona.
- **Comparar a chave em texto no banco:** viola a regra de não armazenar
  segredos.
