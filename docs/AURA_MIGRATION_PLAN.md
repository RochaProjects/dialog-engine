# Plano de consolidação do Dialog Engine na extensão Aura

Objetivo: o fork deve gerar um único JAR `AuraExtension`, carregado e atualizado
como dependência do AuraEssentials. Esse JAR contém o runtime do Dialog Engine
e a integração Aura; não se instala outro `DialogEngine.jar` como plugin Bukkit.
Manter `extensionDependencies.dialogengine.enabled: true`.

Este plano separa validação de build/testes de validação em servidor. O build
local e os testes automatizados passaram com JDK 21; ainda não foi executado
servidor. O workflow de CI está preparado, mas precisa do secret de leitura do
repositório privado AuraEssentials.

## Estado atual

- [x] Fork criado em `RochaProjects/dialog-engine`.
- [x] Clone local criado ao lado do repositório AuraEssentials.
- [x] Remotes configurados: `origin` aponta para o fork e `upstream` para
  `resourcepack-ai/dialog-engine`.
- [x] Estrutura do Dialog Engine e sua API pública inspecionadas.
- [x] Integração Aura atual inspecionada: menus de jogador, mundos, NPCs,
  ações administrativas, recursos desenhados e conexão com o Dialog Engine.
- [x] Recursos YAML e desenhados da extensão copiados para os recursos do fork.
- [x] Auditoria estática da extensão atual: os 75 caminhos do manifesto de
  desenhos existem no JAR-fonte; os 77 arquivos da pasta desenhada, os dois
  mapas administrativos e o YAML de entrada foram comparados com a extensão
  atual. Os assets desenhados comparados são idênticos; o YAML de entrada foi
  movido para o namespace `aura_dialogengine`.
- [ ] Os 19 desenhos sem `dialogs.json` pré-compilado dependem de redraw pelo
  Studio em runtime; apenas `worlds_dynamic` tem saída compilada nos recursos.
  O log do servidor mostra timeouts em alguns redraws, então a paridade visual
  completa ainda depende de esses desenhos serem gerados com sucesso.
- [x] Arquivos `icons/` e o ZIP de distribuição da extensão antiga foram
  procurados no código: não são carregados pelo runtime; os arquivos efetivos
  de desenho são os listados nos manifestos `drawn/*/files.txt`.
- [x] O ponto de entrada foi convertido para `AuraExtension`; o fork declara
  `id=dialogengine`, preservando o carregamento pela dependência do Aura.
- [x] O runtime passou a aceitar a pasta/configuração da extensão, e foi
  adicionada migração não destrutiva dos dados do antigo plugin `DialogEngine`.
- [x] A API estática é limpa em `finally` no desligamento do runtime, inclusive
  se `Engine.shutdown()` falhar.
- [x] A busca de packs para ícones de itens também inclui a pasta de dados do
  plugin hospedeiro AuraEssentials, que antes era automaticamente excluída
  quando o Dialog Engine era um plugin Bukkit separado.
- [x] O fork compila contra a API Paper exigida pelo Aura; o adaptador de
  diálogos exclusivo do Spigot foi removido, e os diálogos próprios continuam
  usando o codec Paper com fallback para `/dialog`.
- [x] `./gradlew clean build` e todos os testes passaram localmente com JDK 21,
  usando o JAR local do AuraEssentials como dependência somente de compilação.
- [x] O JAR resultante contém o descriptor `aura-extension.properties` e o
  ponto de entrada Aura, sem `plugin.yml` nem `SpigotDialogs`.
- [x] `/gui mundos` abre o inventário para Java; a ação de NPC `gui mundos`
  prioriza o Dialog Engine desenhado quando a extensão está carregada e usa o
  inventário como fallback. Bedrock usa o Dialog nativo do Paper em ambas.
- [x] O artefato antigo no GitLab era a integração legada `1.0.8`
  (`main=com.rogih.extensions.dialogengine.DialogEngineExtension`), que procura
  um plugin Bukkit separado `DialogEngine`.
- [x] O JAR consolidado `1.0.0` foi publicado e verificado no GitLab
  (commit `1715e111012c`, SHA-256
  `8db735967df82f287fd23c67a3a22edaa603d8d7115c0994f8c39c02385ecd7f`).
- [x] O log do servidor confirmou que o runtime incorporado habilitou, registrou
  21 diálogos, publicou o pack e o cliente carregou o pack do DialogEngine.
  Alguns redraws pelo Studio sofreram timeout; o teste dos comandos de mundos
  e da abertura de todos os desenhos continua pendente.
- [x] Workflow GitHub Actions compila o JAR do AuraEssentials usado na
  compilação, executa `clean build` com Java 21 e publica o JAR da extensão
  como artefato do workflow; requer o secret `AURAESSENTIALS_READ_TOKEN` com
  leitura do repositório privado AuraEssentials.
- [ ] Configurar o secret, confirmar que a execução do workflow passa e
  validar em servidor. A primeira execução confirmou que o checkout requer
  autenticação; falhou antes de compilar.

## Implementado no código; build/testes locais aprovados, servidor pendente

- O build está configurado para produzir o JAR da extensão Aura, em vez de um
  plugin Bukkit independente.
- A dependência automática do AuraEssentials continua ativa; os comandos
  `/menu`, `/gui mundos`, ações `gui mundos` de NPC e `/menuadmin` continuam
  chegando à extensão pelos pontos de entrada existentes.
- Menus Java/Bedrock, seletor dinâmico de mundos, telas administrativas,
  ações customizadas e sincronização do resource pack foram portados junto
  com a integração existente, agora inicializados pelo ciclo de vida Aura.
- O build usa o JAR local do AuraEssentials como dependência `compileOnly`;
  por padrão espera
  `../auraessentials_plugin/target/auraessentials-1.0.6.jar`, ajustável com
  `-PauraEssentialsJar=/caminho/para.jar`.
- Dados anteriores em `plugins/DialogEngine/` são copiados apenas para
  arquivos ausentes na pasta de dados da extensão; os originais não são
  apagados.
- A atualização de configuração antiga e o refresh de desenhos de amostra sem
  edição foram portados; `worlds.playerCountMax` continua aceito como chave
  antiga. `AI-GUIDE.md` é atualizado em cada início.
- O build usa a versão do descriptor da extensão, não a versão do JAR principal
  Aura, para identificar o runtime no editor e no serviço de hospedagem de pack.
- O atualizador do Aura aceita os dois nomes de classe principal durante a
  transição; URL, SHA-256 e versão do manifesto ainda precisam apontar para o
  artefato consolidado depois da publicação autorizada.
- O teste de manifesto e a suíte automatizada passaram no build local.

## Escopo funcional a preservar

- [x] Implementação estática do menu Java, do fallback Bedrock por Java Dialog
  e da rota Java do AuraClient conferida contra a extensão atual.
- [x] Implementação estática do seletor de mundos, paginação, população,
  bloqueios, teleporte, `/gui mundos` e ação de NPC conferida.
- [x] Implementação estática das telas administrativas Aura, ações,
  permissões e persistência conferida.
- [x] Registrar/instalar os diálogos YAML e desenhados empacotados; a API
  `installDrawn` preserva os desenhos que o servidor personalizou.
- [ ] Confirmar por teste de servidor a instalação, atualização e preservação
  dos arquivos personalizados.
- [ ] Validar em servidor a integração do resource pack Aura e os conflitos
  de shaders entre plugins; a API compartilhada de shaders usa o nome do
  plugin Bukkit, enquanto esta extensão é hospedada por `AuraEssentials`.
  `SiblingPacks.rank()` não reconhece `AuraEssentials` como `DialogEngine`;
  a colaboração de shaders com RP Engine/MC GUI precisa de uma solução de
  identidade lógica no `plugin-common` e dos consumidores correspondentes.
  Isso não pode ser resolvido somente neste repositório, e permanece como
  bloqueio conhecido para declarar compatibilidade completa de shaders.
- [x] Implementação estática de tradução, idioma do jogador, placeholders e
  fallbacks conferida contra a extensão atual.

## Plano de trabalho

### 1. Definir o limite de integração

- [x] Mapear as chamadas da extensão aos managers e APIs de AuraEssentials.
- [x] Executar o runtime dentro do ciclo de vida `AuraExtension` e acessar a
  API pública do AuraEssentials.
- [x] Removida a dependência de `JavaPlugin.getProvidingPlugin` no caminho
  Folia: o runtime fornece o plugin hospedeiro ao agendador.
- [ ] Validar dependências Paper/Folia em servidor; o README só promete Paper
  e a integração Aura ainda usa o Bukkit scheduler em alguns caminhos.
- [x] Preservar os pontos de entrada e permissões fornecidos pelo Aura.

### 2. Migrar os recursos de jogador

- [x] Portar o menu principal e suas telas (loja, casas, warps, missões,
  regras, TPA e páginas).
- [x] Conferidos estaticamente managers/módulos opcionais, validações,
  limites, permissões e mensagens; mantido fallback para a configuração
  legada `worlds.playerCountMax`.

### 3. Migrar mundos, NPCs e Bedrock

- [x] Portar o seletor dinâmico de mundos, páginas e regras de bloqueio.
- [x] Conectar `/gui mundos` ao inventário Java e as ações `gui mundos` dos
  NPCs ao Dialog Engine desenhado, com fallback para inventário se a extensão
  não estiver carregada.
- [x] Preservar a escolha entre forms locais e Java Dialog para Bedrock, sem
  exigir AuraAPIForms no proxy quando Geyser já traduz o diálogo.
- [ ] Validar em servidor cliques e teleportes em mundos carregados/não carregados,
  manutenção ativa e mundo inacessível.

### 4. Migrar administração e recursos desenhados

- [x] Portar telas administrativas, navegação, edição de configurações e
  permissões de administrador.
- [x] Incorporar os arquivos de diálogos desenhados e seus recursos ao
  mecanismo de distribuição do Dialog Engine, respeitando arquivos alterados
  pelo servidor.
- [x] Portar as ações customizadas; o registro continua usando a API pública
  do runtime incorporado à extensão.
- [ ] Validar integração de packs/shaders e envio do pack antes de abrir cada
  tela desenhada.

### 5. Preservar a dependência de extensão do AuraEssentials

- [x] Manter o ID `dialogengine` e a dependência automática ligada no
  AuraEssentials.
- [x] Atualizar URL e SHA-256 do manifesto remoto e local para o artefato
  consolidado `1.0.0`; o script também permite republicar conteúdo diferente
  com a mesma versão quando `--replace-same-version` é passado.
- [x] Atualizados os validadores de download e atualização do Aura para aceitar
  o novo `main` do fork e, durante a transição, o `main` legado.
- [x] Descriptor do fork estático e compatível com `ExtensionManager`; a
  confirmação do JAR gerado continua pendente de build autorizado.
- [x] README documenta migração sem apagar dados, remoção do plugin Bukkit
  antigo e procedimento de reversão.
- [x] O atualizador independente do Dialog Engine foi substituído pelo fluxo de
  atualização da extensão Aura; a permissão sem uso `dialogengine.update` foi
  removida. A configuração `update-check` e telemetria legadas não são migradas.

### 6. Validar antes de publicar

- [x] Adicionado teste estático sem servidor que verifica os caminhos listados
  no manifesto de recursos desenhados; executado com sucesso no build local.
- [ ] Adicionar/validar cobertura sem servidor para as rotas de comando.
- [x] Executar `clean build` e testes automatizados do Dialog Engine com JDK 21.
- [ ] Validar o carregamento em servidor Paper compatível.
- [ ] Testar Java com e sem AuraClient; Bedrock com proxy Geyser e, se
  disponível, Geyser/Floodgate local.
- [ ] Testar `/gui mundos` em Java e Bedrock, entrada por NPC, telas
  administrativas e packs.
- [ ] Confirmar que o runtime e os diálogos próprios do Dialog Engine continuam
  funcionais quando carregados como extensão Aura.
- [ ] Confirmar os direitos/licença da integração Aura incorporada antes de
  distribuir. O fork contém `LICENSE` GPL-3.0; preservar a licença e fornecer
  o código-fonte correspondente ao binário publicado.
- [ ] Documentar que o AuraEssentials instala/atualiza a extensão consolidada;
  não instalar separadamente o plugin Bukkit original.
- [ ] Publicar/distribuir o JAR fora do artefato do workflow somente após
  autorização explícita.

## Referências locais

- Extensão atual: `auraessentials_plugin/extensions/aura-dialog-engine-extension/`
- Integração principal atual:
  `auraessentials_plugin/extensions/aura-dialog-engine-extension/src/main/java/com/rogih/extensions/dialogengine/DialogEngineIntegration.java`
- API pública do Dialog Engine:
  `dialog-engine/src/main/java/ai/resourcepack/dialogs/api/DialogEngineAPI.java`
- Ponto de entrada da extensão consolidada:
  `dialog-engine/src/main/java/ai/resourcepack/dialogs/aura/DialogEngineExtension.java`
