# Drive institucional — roteiro de estabilização e lançamento

## Candidatos e autoridade

- Database #95 (HEAD fd5374ec6cd394ca9903e13d447edf98bd90d905): migrations Flyway até V20261201_003.
- API: branch desta revisão; incorpora #170 e as correções de estabilização.
- Front #171 (HEAD af7dc481d3c456d5108260c70c8cdea4b669ee43): explorador e administração.
- Coddy não participa. Plataforma institucional não é uma permissão global concedida por um admin de qualquer Community.
- Não mergear as PRs intermediárias individualmente. Conferir ancestry, HEAD, divergência da main, reviews, threads e checks atuais. Revalidar a combinação com a main atual.
- Não executar migrations, DML ou testes com o datasource compartilhado. Não copiar credenciais reais para Actions, preview ou logs.

## Gates

1. CI Database, API e Front verdes; job Drive disposable integration verde, com execução efetiva (não skipped).
2. Ambiente isolado com DB descartável migrado pelo Database, API e Front candidatos, conta Google de teste e documentos sintéticos. Preview Firebase sozinho não garante API isolada: verificar URL efetiva antes de entrar.
3. OAuth institucional: mesmo subject verificado, escopo drive.file, raiz privada, Picker autoriza pastas e ancestrais; staging privado fora da raiz; comprovar se metadados de My Drive root são visíveis. Não ampliar para drive completo para contornar falha.
4. Somente após registrar evidência dos casos abaixo, decidir quais flags habilitar. Se algum caso falhar, a funcionalidade correspondente permanece desligada.

## Configuração isolada

Usar configuração/secret store do ambiente, nunca commitar valores. Validar GOOGLE_DRIVE_ENABLED, GOOGLE_DRIVE_CLIENT_ID, GOOGLE_DRIVE_CLIENT_SECRET, GOOGLE_DRIVE_ACCOUNT_EMAIL, GOOGLE_DRIVE_ROOT_FOLDER_ID, GOOGLE_DRIVE_ENCRYPTION_KEY, app.base-url e redirect URI exata. Picker exige configuração da API key e project number do mesmo projeto OAuth. Para confirmação de identidade de membros, GOOGLE_CLIENT_ID e origens autorizadas do Google Identity Services.

Inicialmente todas as novas flags desligadas. Ativar somente no ambiente isolado, por grupos:

| Grupo | Flags |
| --- | --- |
| Busca, auditoria | GOOGLE_DRIVE_SEARCH_ENABLED, GOOGLE_DRIVE_AUDIT_ENABLED |
| Operações de arquivo | GOOGLE_DRIVE_CREATE_FOLDER_ENABLED, GOOGLE_DRIVE_RENAME_ENABLED, GOOGLE_DRIVE_TRANSFER_ENABLED, GOOGLE_DRIVE_TRASH_ENABLED |
| Streaming | GOOGLE_DRIVE_STREAM_DOWNLOAD_ENABLED |
| Upload owner-only | GOOGLE_DRIVE_UPLOAD_CLEANUP_ENABLED, GOOGLE_DRIVE_UPLOAD_PILOT_ENABLED; GOOGLE_DRIVE_UPLOAD_STAGING_FOLDER_ID obrigatório |
| Substituição owner-only | GOOGLE_DRIVE_REVISION_HISTORY_ENABLED, GOOGLE_DRIVE_REPLACEMENT_COMMIT_ENABLED; dependências do upload |
| Editor | GOOGLE_DRIVE_EXTERNAL_EDITOR_ENABLED |
| Compartilhamento temporário | GOOGLE_DRIVE_EXTERNAL_RECONCILE_ENABLED, GOOGLE_DRIVE_EXTERNAL_ADMIN_ENABLED, GOOGLE_DRIVE_EXTERNAL_GRANT_ENABLED; dependências do editor |
| Pasta na lixeira | GOOGLE_DRIVE_FOLDER_TRASH_ENABLED: manter desligada enquanto drive.file não garantir visibilidade suficiente |

## Matriz de validação (nenhum caso manual marcado como executado)

| Caso | Evidência esperada |
| --- | --- |
| Owner, membro autorizado, membro sem autorização, admin de outra Community | Apenas mounts permitidos; IDs diretos, ancestrais, áreas aninhadas e mudanças de conta não vazam dados |
| Navegação/preview/pesquisa | Nomes, breadcrumbs, páginas vazias filtradas, cancelamento, arquivos fora da raiz, atalhos, itens ocultos e revogação durante leitura |
| Upload pequeno e grande sintético | CORS, URL resumable exata, 308/Range/status probe, cancelamento, conexão interrompida, tamanho/checksum e publicação; monitorar RAM e disco da API |
| Orçamento e desconexão | Reservas pendentes inclusive expiradas/canceladas ocupam limite global; desconexão bloqueada enquanto upload ou ACL precisar de reconciliação |
| Download | POST de ticket sem query, consumo único, expiração, navegador/iframe/CSP, revogação, arquivo truncado, memória estável |
| CRUD | Criar/renomear, mover por arraste desktop e toque, copiar/colar, restauração; verificar versão, origem/destino, operação incerta e nenhuma repetição cega |
| Substituição | Mesmo file ID, checksum e versão, sem garantia customizada de retenção; timeout do proxy e recuperação de status |
| Editor | Google Identity Services, nonce/audience/subject, conta errada, validade no provedor, writer sem reshare, duas pessoas editando |
| Revogação | Retirada de cargo, unlink, expiração, perda de conexão, pedido administrativo, acesso pelo URL direto; outro colaborador permanece autorizado |
| Auditoria | União SQL real, escopo, estado pendente vs evento confirmado, paginação e EXPLAIN em volume representativo |

## Bloqueios conhecidos

- drive.file não prova inexistência de descendentes invisíveis. Não liberar exclusão de pastas nem movimentações de árvores não inspecionadas antes de avaliar o risco; pasta protegida/raiz nunca deve ser movida ou excluída.
- Google não oferece CAS transacional para todas as mutações. Evitar alterações manuais simultâneas no piloto.
- Acesso externo previamente criado fora da plataforma não é revogado pela plataforma. Revogação de concessões temporárias é periódica e não instantânea; expiração nativa precisa de prova.
- Sessões de upload podem sobreviver ao prazo local. Limite de reservas não é garantia de quota física do Google; lixo e resultados ambíguos podem manter espaço ocupado. Não apagar permanentemente.
- Operações incertas exigem reconciliação; não repetir automaticamente nem limpar registros por DML. Alteração de root/conta/staging pode impedir reconciliação; congelar configuração até encerramento das pendências.
- Limites de RAM/proxy e consulta de recursos ocultos históricos precisam de medição. Auditoria não representa todo acesso de leitura e alterações externas.
- Primeiro piloto: owner e pequena área sintética; depois somente membros expressamente autorizados. Sem abertura geral até testes de isolamento.

## Ordem de rollout (exige autorização)

Backup verificado e Flyway validate/migrate primeiro; confirmar versão e integridade. Depois API, com funcionalidades de risco desligadas, validar saúde e regressões, depois Front. Habilitar por grupo após evidências. Se houver incidente, suspender novas operações e permissões, manter reconciliadores necessários funcionando enquanto existirem pendências. Não remover schema por rollback destrutivo nem desconectar a credencial enquanto houver concessões/limpeza em aberto. Rollback de código só se compatível com o schema aditivo e sem interromper reconciliação.

Registrar evidências sem URLs de sessão, credenciais, tokens ou dados pessoais reais.
