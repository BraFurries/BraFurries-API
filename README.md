# BraFurries API

API central da [BraFurries](https://brafurries.com.br), plataforma de gestão de comunidades, eventos, equipes e artistas. Concentra as regras de negócio, a autorização e a auditoria usadas pelo site e pelo [Coddy](https://coddy.brafurries.com.br), o bot da plataforma no Discord.

> **English:** Java 21 and Spring Boot backend for BraFurries, a multi-tenant platform for managing online communities, events, teams and artists.

**Java 21 · Spring Boot 3.5 · Spring Security · Spring Data JPA · MariaDB · Docker**

## O que ela faz

- **Identidade:** login local, com Google ou com Discord, sessões com renovação de token, confirmação de e-mail e recuperação de conta.
- **Comunidades:** membros, times, cargos e permissões, com dados separados por comunidade.
- **Eventos:** cadastro, aprovação, equipe, transferência de organização e sincronização com o Google Calendar.
- **Processos seletivos:** etapas configuráveis, provas com correção automática, avaliação, votação e decisão.
- **Creator Studio:** pedidos, etapas e planejamento de produção para artistas.
- **Gestão comercial:** catálogo, contratos, vendas e repasses a artistas.
- **Coddy:** configuração dos servidores do Discord feita pelo painel e aplicada pelo bot.
- **Administração:** usuários, parceiros, métricas, incidentes e auditoria.

## Arquitetura

```mermaid
flowchart LR
  Front["Front-end Angular"] --> API["BraFurries API"]
  Coddy["Coddy no Discord"] <--> API
  API --> DB[("MariaDB")]
  Coddy --> DB
  API --> Ext["Google, Discord e Cloudflare R2"]
```

Decisões que orientam o projeto:

- **A API decide e o Coddy executa.** Regras e permissões ficam aqui. O bot aplica o resultado no Discord e informa o que observou.
- **Comunidade é a unidade de isolamento.** Consultas, permissões e caches levam em conta a comunidade.
- **O schema tem dono único.** A API não cria nem altera tabelas (`ddl-auto=none`). As mudanças ficam no BraFurries-Database.
- **O fluxo é previsível:** controller, DTO, service, repository e entidade.

Mais detalhes em [ARCHITECTURE.md](ARCHITECTURE.md).

## Como executar

Requisitos: Java 21 e um MariaDB **isolado**, com o schema do BraFurries-Database aplicado.

1. Crie um arquivo `.env` na raiz, com valores próprios de desenvolvimento. Grupos principais:

| Grupo | Variáveis |
|---|---|
| Banco | `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USERNAME`, `DB_PASSWORD` |
| Sessão | `JWT_BASE_KEY`, `JWT_EXPIRATION`, `JWT_REFRESH_EXPIRATION` |
| URLs | `BASE_URL`, `FRONTEND_URL`, `CORS_ALLOWED_ORIGINS` |
| E-mail | `SMTP_HOST`, `SMTP_PORT`, `SMTP_USERNAME`, `SMTP_PASSWORD` |
| Arquivos | `R2_ENDPOINT`, `R2_BUCKET`, `R2_ACCESS_KEY`, `R2_SECRET_KEY` |

A lista completa está em [`application.properties`](src/main/resources/application.properties).

2. Inicie a aplicação:

```bash
./mvnw spring-boot:run
```

Nunca use credenciais de produção no ambiente local. A documentação OpenAPI exige uma conta de administrador ou desenvolvedor.

## Testes

```bash
./mvnw test
./mvnw -Dtest=NomeDoTeste test
```

São mais de 1.900 testes automatizados. Parte deles sobe um MariaDB descartável com Testcontainers e precisa do Docker. O CI também procura segredos no histórico com Gitleaks.

## Documentação

- [Arquitetura](ARCHITECTURE.md)
- [CI e deploy de produção](docs/production-deploy.md)
- [Recuperação de senha e SMTP](docs/password-recovery-and-smtp.md)
- [Contratos e decisões por funcionalidade](docs/)

## Ecossistema

| Repositório | Papel |
|---|---|
| [BraFurries-API](https://github.com/BraFurries/BraFurries-API) | Regras de negócio, autorização e contratos (Java e Spring Boot) |
| [BraFurries-Front-End](https://github.com/BraFurries/BraFurries-Front-End) | Site, painel da plataforma e painel do Coddy (Angular) |
| [BraFurries-Discord](https://github.com/BraFurries/BraFurries-Discord) | Coddy, bot que observa e executa ações no Discord (Python) |
| [BraFurries-Database](https://github.com/BraFurries/BraFurries-Database) | Autoridade do schema e das migrations (MariaDB e Flyway) |

## Autor

Criado e mantido por [Fernando Ribeiro](https://github.com/ferlicio), fundador da BraFurries.

## Licença

[CC BY-NC-ND 4.0](LICENSE.md): uso não comercial, com atribuição e sem obras derivadas.
