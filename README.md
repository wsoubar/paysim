# pag — laboratório de arquitetura de pagamentos

Projeto de estudo com uma API de pagamentos em monólito modular
(`payments-api`) e um simulador de PSP separado (`psp-simulator`).

## Ferramentas deste estudo

O planejamento e a organização do desenvolvimento são feitos com o **Claude AI
Web Free**; a execução das tarefas fica a cargo do **OpenCode**.

Este projeto está sendo desenvolvido com o **OpenCode** utilizando **modelos
free**. O primeiro modelo utilizado foi o **DeepSeek V4.1 Flash Free**.

- Comece por [`AGENTS.md`](AGENTS.md) para visão geral, convenções e comandos.
- Arquitetura: [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md)
- Domínio e estados: [`docs/DOMAIN.md`](docs/DOMAIN.md)
- Cenários do simulador: [`docs/SIMULATOR.md`](docs/SIMULATOR.md)
- Fases e critérios de aceite: [`docs/PHASES.md`](docs/PHASES.md)
- Decisões registradas: [`docs/adr/`](docs/adr/README.md)

```bash
cp .env.example .env
make up     # sobe postgres, payments-api e psp-simulator
make test   # testes dos dois projetos (requer Docker)
make down
```
