# Andamento da Fase 3B

- Estado — fase pausada com implementação parcial de entrada e saída. Este
  checkpoint reúne código, migrações, testes e o roteiro E2E em um commit
  local para retomada. A tag `fase-3a` continua apontando para o MVP validado.
- Entrada — assinatura HMAC sobre corpo bruto, inbox transacional, transições
  compatíveis e cenários atrasado e duplicado no simulador.
- Saída — cadastro por comerciante, segredos cifrados, consumo de eventos
  Kafka, entrega assinada persistida e retentativas.
- Validação — testes focados de API passaram (9), simulador passou (20),
  suíte completa antes do último teste Kafka passou (180 + 20); após
  acrescentar o teste de consumo Kafka, `OutboxRelayIntegrationTest`
  passou isoladamente. Ainda falta o E2E integrado das duas frentes.
- Decisões provisórias — cadastro habilitado somente nos perfis de estudo
  `dev`, `test` e `local`; proteção de destinos para implantação pública
  continua pendente. Falhas ao persistir eventos de saída bloqueiam a
  partição Kafka e são retentadas sem limite.
- Próxima ação — revisar implementação e contrato, testar fluxo real
  Compose com PSP e endpoint de comerciante, incluindo indisponibilidade,
  atraso e duplicidade. Consolidar documentação e ADR após a validação.
- Revisão integrada — identificada corrida entre captura em andamento e
  webhook de cancelamento, capaz de registrar estado terminal divergente
  do PSP. A solução precisa coordenar operações externas com callbacks de
  forma durável; não considerar a 3B concluída antes de resolvê-la e
  demonstrar o comportamento com teste concorrente.
- O roteiro `scripts/webhook-e2e.sh` é um rascunho, não executado.
  Ainda não comprova integralmente assinatura e deduplicação do PSP.
  A validação focada após revisão passou com 10 testes. No checkpoint,
  foram conferidos o diff e a sintaxe do roteiro, sem nova execução das suítes.
