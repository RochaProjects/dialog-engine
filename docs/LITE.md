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
- Rotas aninhadas iguais a referencia: `menu:dialog` e o menu
  principal customizado (`aura.main-dialog`) com prioridade sobre o
  ChestGUI do core no Java, que vira fallback (engine ausente,
  desativada ou dialog nao abriu); `gui:mundos` e o seletor de
  mundos customizado (`aura.worlds-dialog`) que o NPC com interacao
  `/gui mundos` abre no Java. `/gui mundos` digitado continua
  ChestGUI no Java.
- Comandos standalone: `/dialog [id]`, `/dialogmundos`, `/dialogadmin`,
  `/dialogengine` (`/de`), `/dialogclick`.
- `/dialogmundos` sem dialog configurado abre o menu `mundos` do core
  (ChestGUI no Java, form no Bedrock) via API do lite.
- Bedrock nunca abre dialog da engine: form do core, ou dialog
  vanilla do core quando nao ha API do Floodgate no backend (Geyser
  no proxy traduz).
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
3. ~~Comando aninhado~~ resolvido em 2026-12-18: lite suporta rota
   aninhada (`parentCommand()`) e as rotas `menu:dialog`/`gui:mundos`
   estao registradas, com fallback do core.

Nada disso foi fingido: onde nao ha API, o caminho do core continua
funcionando e o dialog abre o que existe.

## Entrega 2026-12-19

Providers/actions ligados: a integracao registra
dialogengine:player/world/page/refresh/admin_tab/admin_edit e
abre cada dialog com valores reais do core via
ExtensionContext.dialogValues/dialogAction (DialogBridge no
Lite), PT/EN pelo idioma do jogador. UI/desenhos intactos.
Pendente: settings admin preview_* sincronizar com config real.

## Entrega 2026-12-19 (cards + pack unico)

Clique respondido pelo ClickContext (open/refresh/close/stop);
antes o subdialog abria via engine.open e retorno vazio fazia o
redraw enterrar a tela seguinte (cards "sem logica", fechar
redesenhava). Integracao registra as 6 tags, listener de
admin_input (admin_apply) e de settings (modulos aplicam no
Lite). Textura no mesmo ciclo do pack Java principal: assets
desenhados fundidos no bundle do GitLab
(`tools/merge_dialog_into_bundle.py`, idempotente, recusa
colisao), `pack.send: false` por padrao + migracao config v5;
abrir dialog nao envia segundo pack. Dialog novo desenhado no
servidor: refundir bundle ou religar pack.send.
