# Dialog Engine — branch rewrite-lite

Estado: extensao do AuraEssentials **lite** (API `rocha.aura.api.extension`).
A `main` continua sendo a integracao com o AuraEssentials de referencia;
esta branch nao toca nela.

## O que funciona

- Carrega pela pasta `extensions/` do lite (descriptor
  `aura-extension.properties`, id `dialogengine`), com contexto completo:
  pasta de dados `extensions/data/dialogengine/`, `config.yml` proprio,
  logger, idioma, registro de comando/modulo.
- Engine completa: dialogs YAML e desenhados abrem no Java.
- Comandos standalone: `/dialog [id]`, `/dialogmundos`, `/dialogadmin`,
  `/dialogengine` (`/de`), `/dialogclick`.
- `/dialogmundos` sem dialog configurado abre o menu `mundos` do core
  (ChestGUI no Java, form no Bedrock) via API do lite.
- Baixar pela loja de extensoes: `/extencao baixar dialogengine`
  (SHA-256 + descriptor conferidos; comandos entram no proximo restart,
  regra da referencia).

## O que NAO foi portado (decisao do dono)

A integracao da referencia (2.414 linhas) monta menu principal, seletor
de mundos e painel admin como dialogs a partir dos managers antigos,
registra pack extra no gerenciador de resource pack e cai pra form
nativo no Bedrock. A API publica do lite ainda nao expoe esses dados.
Perguntas pra fechar o desenho:

1. Menu principal/admin/mundos viram dialog de verdade (precisa API nova
   no lite com dados vivos dessas telas) ou dialog fica so pra dialogs
   do dono (`/dialog <id>`) e o resto continua ChestGUI/form?
2. Pack desenhado do dialog entra como pack extra registrado pela
   extensao (precisa API de pack extra no lite) ou continua o envio
   proprio da engine no join?
3. Comando aninhado (`/menu dialog`, `/gui mundos`) volta quando o lite
   suportar rota aninhada de extensao, ou standalone basta?

Nada disso foi fingido: onde nao ha API, o caminho do core continua
funcionando e o dialog abre o que existe.
