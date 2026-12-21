# Guia do arquivo de importação de processo seletivo

Este guia acompanha o arquivo `modelo-processo-seletivo.json`. Copie o modelo, troque os textos, apague o que não precisar e importe em **Gestão de recrutamento → Importar de arquivo**.

A importação sempre cria um **rascunho**. Nada é publicado automaticamente e nenhuma inscrição é aberta. Se qualquer parte do arquivo estiver errada, **nada é criado** e a mensagem de erro indica a etapa com problema.

> **Atenção:** o arquivo de uma prova contém o **gabarito**. Guarde-o como informação confidencial e não o compartilhe com candidatos.

## O que o arquivo leva e o que fica de fora

| Entra no arquivo | Fica de fora (configure depois no rascunho) |
|---|---|
| Nome e descrição do processo | Quem revisa cada etapa |
| Etapas, na ordem em que aparecem | Quem decide cada etapa |
| Formulários do candidato e da staff | Candidaturas, notas e qualquer dado de pessoas |
| Política de decisão, tentativas e nota de corte da prova | Publicação e abertura de inscrições |
| Elegibilidade e termos de participação | |

## Estrutura geral

```json
{
  "schema": "brafurries.recruitment.process",
  "version": 1,
  "process": { "title": "...", "description": "..." },
  "eligibility": { ... },
  "termsText": "...",
  "stages": [ { ... }, { ... } ]
}
```

- `schema` e `version` são obrigatórios e devem ter exatamente esses valores.
- `process.title` é obrigatório (até 160 caracteres). `process.description` é opcional (até 10.000).
- `eligibility` e `termsText` são opcionais.
- `stages` é obrigatório: de 1 a 30 etapas.
- O arquivo pode ter até 1 MB.

## Elegibilidade (`eligibility`)

| Campo | Regra |
|---|---|
| `minMembershipDays` | Dias mínimos como membro, de 0 a 3650 |
| `requiredRoleMode` | `ANY` (qualquer um dos cargos) ou `ALL` (todos os cargos) |
| `requiredRoles` | Lista de **nomes** de cargos da Community. Não repita nomes |
| `noActivePunishments` | `true` exige não ter punições ativas |
| `punishmentFreeMonths` | Meses sem punição, de 0 a 120 |
| `networkRequirements` | Até 10 redes: `{ "networkType": "DISCORD", "networkName": "Nome do servidor", "minDays": 0 }` |

Cargos e redes são procurados **pelo nome** (sem diferenciar maiúsculas) na Community onde você importa. Só cargos ativos valem. Se algum nome não for encontrado, ou existir mais de um com o mesmo nome, a importação é recusada e a mensagem lista os nomes problemáticos. O único tipo de rede aceito hoje é `DISCORD`.

## Termos (`termsText`)

Texto que o candidato aceita ao se inscrever. Precisa ter de 20 a 12.000 caracteres.

## Etapas (`stages`)

Cada etapa tem:

| Campo | Regra |
|---|---|
| `internalName` | Nome interno, obrigatório, até 160 caracteres |
| `publicName` | Nome mostrado ao candidato, obrigatório, até 160 caracteres |
| `stageType` | Um dos tipos abaixo |
| `candidateForm` | Perguntas feitas ao candidato. Só em `APPLICATION` e `AUTO_EVALUATION` |
| `staffForm` | Perguntas do parecer da staff. Em todos os tipos **exceto** `AUTO_EVALUATION` |
| `decisionPolicy` | Como a etapa é decidida. Não use em `AUTO_EVALUATION` |
| `attemptPolicy` e `gradePolicy` | Só em `AUTO_EVALUATION` |

Tipos de etapa: `APPLICATION` (inscrição), `ANALYSIS` (análise), `HUMAN_EVALUATION` (avaliação humana), `AUTO_EVALUATION` (prova automática), `INTERVIEW` (entrevista), `DECISION` (decisão) e `CUSTOM` (personalizada).

A ordem das etapas no arquivo é a ordem do processo.

### Formulários (`candidateForm` e `staffForm`)

Um formulário é `{ "questions": [ ... ] }` com até 60 perguntas.

| Campo da pergunta | Regra |
|---|---|
| `id` | Obrigatório e único no formulário. Começa com letra; use letras, números, `_` ou `-` (até 64) |
| `label` | Texto da pergunta, até 500 caracteres |
| `type` | `SHORT_TEXT`, `LONG_TEXT`, `SINGLE_CHOICE`, `MULTIPLE_CHOICE`, `YES_NO`, `NUMBER`, `SCALE`, `DATE`, `LINK` ou `CONSENT` |
| `required` | `true` ou `false` |
| `options` | Só em `SINGLE_CHOICE` e `MULTIPLE_CHOICE`: de 2 a 20 itens `{ "id": "a", "label": "..." }` (rótulo até 300; `id` segue a regra acima e não repete) |
| `minValue` e `maxValue` | Só em `NUMBER` e `SCALE`. Em `SCALE` são obrigatórios, entre 0 e 10, com mínimo menor que máximo |
| `points` e `correctAnswers` | **Só em `AUTO_EVALUATION`.** Veja abaixo |

### Prova automática (`AUTO_EVALUATION`)

A prova usa `candidateForm` e precisa ter ao menos uma pergunta. Só perguntas objetivas são aceitas: `SINGLE_CHOICE`, `MULTIPLE_CHOICE`, `YES_NO`, `NUMBER` e `SCALE`. Toda pergunta precisa de:

- `points`: de 1 a 10.000.
- `correctAnswers`: o gabarito, sem repetições.
  - `SINGLE_CHOICE`, `YES_NO`, `NUMBER` e `SCALE`: exatamente uma resposta.
  - `MULTIPLE_CHOICE`: uma ou mais, e todas precisam existir em `options`.
  - Em `SINGLE_CHOICE` e `MULTIPLE_CHOICE`, escreva os `id` das alternativas, não o texto. Em `YES_NO`, escreva `"true"` ou `"false"`. Em `NUMBER` e `SCALE`, escreva o número como texto e dentro de `minValue` e `maxValue`.

**`attemptPolicy`** (todos os campos abaixo são obrigatórios, exceto `deadlineAt` e `maxFocusLosses`):

| Campo | Regra |
|---|---|
| `maxAttempts` | De 1 a 5 |
| `timeLimitSeconds` | De 60 a 14.400 (4 horas) |
| `hardDeadline` | `true` ou `false` |
| `deadlineAt` | Data e hora final no formato `2027-03-01T23:59:00Z`. **Precisa estar no futuro** no momento da importação |
| `maxFocusLosses` | Saídas da tela permitidas, de 1 a 10 |
| `blockCopy` | `true` bloqueia copiar e colar |

**`gradePolicy`**:

| Campo | Regra |
|---|---|
| `passingPercentage` | Nota de corte de 1 a 100, com até 2 casas decimais. Abaixo dela a etapa reprova automaticamente |
| `autoApprovePercentage` | Opcional: nota a partir da qual a aprovação é automática, maior que a de corte e até 100. Sem ele, a nota de corte aprova e reprova (corte rígido). Com ele, notas entre as duas esperam a decisão de uma pessoa |
| `resultStrategy` | `BEST` (melhor tentativa) ou `LAST` (última tentativa) |
| `scoreVisibility` | `PRIVATE` (padrão), `AFTER_SUBMISSION` ou `AT_TIME` |
| `scoreReleaseAt` | Obrigatório só com `AT_TIME`: data e hora de liberação da nota |

### Política de decisão (`decisionPolicy`)

```json
{ "reviewMode": "INDIVIDUAL", "decisionMode": "MANUAL", "minimumAssessments": 1 }
```

| Campo | Regra |
|---|---|
| `reviewMode` | `INDIVIDUAL` (exige `minimumAssessments` igual a 1) ou `COLLECTIVE` (exige 2 ou mais) |
| `decisionMode` | `MANUAL` ou `AUTOMATIC_VOTE` |
| `minimumAssessments` | De 1 a 20 |
| `minimumVotes` | Só com `AUTOMATIC_VOTE`: de 2 a 20 |
| `tiePolicy` | Só com `AUTOMATIC_VOTE`: `REJECT_ON_TIE` ou `MANAGER_OVERRIDE` |

| `automatic` | `true` faz o sistema decidir a etapa a partir dos pareceres dos avaliadores, sem votação. Não combina com `AUTOMATIC_VOTE` |
| `scoreRejectBelow` | Só com `automatic`: média das notas abaixo desta reprova automaticamente (0 a 100) |
| `scoreApproveFrom` | Só com `automatic`: média das notas igual ou acima desta aprova automaticamente. Use o mesmo valor de `scoreRejectBelow` para um corte rígido; com valor maior, a faixa entre os dois espera a decisão de uma pessoa |

Com `automatic` e sem as notas de corte, cada avaliador informa aprovar ou reprovar: com um avaliador, a decisão dele vale; com vários, decide a maioria dos `minimumAssessments`. Empate e faixa intermediária sempre esperam uma pessoa decisora. Para exigir sempre uma decisão humana, deixe `automatic` fora. A aprovação ou reprovação automática nunca é publicada ao candidato: a publicação continua manual.

`AUTOMATIC_VOTE` exige `reviewMode` `COLLECTIVE`. Sem `decisionPolicy`, a etapa usa o padrão (avaliação individual e decisão manual).

## Depois de importar

1. Abra o rascunho criado e revise etapas, formulários e regras.
2. Atribua revisores e decisores de cada etapa.
3. Publique o processo e, só então, abra as inscrições.

Se a tela indicar que o processo ainda não pode ser publicado, a lista de bloqueios mostra o que falta.
