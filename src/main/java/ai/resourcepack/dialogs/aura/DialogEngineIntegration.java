package ai.resourcepack.dialogs.aura;

import ai.resourcepack.dialogs.api.ClickContext;
import ai.resourcepack.dialogs.api.event.DialogClickEvent;
import ai.resourcepack.dialogs.api.event.DialogSettingChangeEvent;
import ai.resourcepack.dialogs.core.Engine;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import rocha.aura.api.extension.ExtensionContext;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Lite integration (rewrite-lite branch).
 *
 * The reference integration (main branch) is wired straight into the
 * old AuraEssentials managers. On the lite, the core feeds this
 * extension through ExtensionContext.dialogValues/dialogAction
 * (DialogBridge in the lite): real values for every placeholder
 * the drawn dialogs reference and dispatch for every
 * [dialogengine:*] action, with the reference screen flow (main
 * cards, shop category/product/quantity, missions, homes, warps,
 * tpa, rules, worlds, admin tabs/edit). The UI/drawings are
 * untouched; this only wires clicks to the core.
 *
 * Clicks are answered through the ClickContext, like the
 * reference: open carries fresh values and keeps [back], close
 * really closes, refresh redraws with fresh values, stop stays.
 * Answering by engine.open alone left close/noop/command clicks
 * unanswered, and the drawn-dialog redraw then buried whatever
 * the click had opened (the "cards sem logica" bug).
 */
final class DialogEngineIntegration implements Listener {
    private final ExtensionContext context;
    private final Engine engine;

    DialogEngineIntegration(ExtensionContext context, Engine engine) {
        this.context = context;
        this.engine = engine;
    }

    void connect() {
        engine.registerAction(context.plugin(), "dialogengine:player",
                (click, argument) -> dispatch(click, argument));
        engine.registerAction(context.plugin(), "dialogengine:world",
                (click, argument) -> dispatch(click,
                        "world " + argument));
        engine.registerAction(context.plugin(), "dialogengine:page",
                (click, argument) -> dispatch(click,
                        "worldpage " + argument));
        engine.registerAction(context.plugin(), "dialogengine:refresh",
                (click, argument) -> dispatch(click, "refresh"));
        engine.registerAction(context.plugin(), "dialogengine:admin_tab",
                (click, argument) -> dispatch(click,
                        "admin_tab " + argument.trim()));
        engine.registerAction(context.plugin(), "dialogengine:admin_edit",
                (click, argument) -> dispatch(click,
                        "admin_edit " + argument.trim() + " "
                                + click.dialogId()));
        Bukkit.getPluginManager().registerEvents(this, context.plugin());
        context.logger().info("Dialog Engine lite integration: "
                + engine.ids().size() + " dialogs loaded, providers on.");
    }

    /**
     * One click, answered through its context. The core returns a
     * token: open:<id>, refresh:<id>, close or stop (stay; any
     * message was already sent). Anything else is treated as stop
     * so a click never closes silently.
     */
    private void dispatch(ClickContext click, String op) {
        Player player = click.viewer();
        String token = context.dialogAction(player,
                op == null ? "" : op);
        if (token == null) {
            click.stop();
            return;
        }
        if (token.equals("close")) {
            click.close();
        } else if (token.startsWith("open:")) {
            String next = token.substring("open:".length());
            syncAdminSettings(player, next);
            click.open(next, freshValues(player, next));
        } else if (token.startsWith("refresh:")) {
            String next = token.substring("refresh:".length());
            if (next.equals(click.dialogId())) {
                freshValues(player, next).forEach(click::set);
                click.refresh();
            } else {
                click.open(next, freshValues(player, next));
            }
        } else {
            click.stop();
        }
    }

    private Map<String, String> freshValues(Player player,
                                            String dialogId) {
        Map<String, String> values = new LinkedHashMap<>(
                context.dialogValues(player, dialogId));
        values.put("player", player.getName());
        values.put("language", context.activeLanguage());
        return values;
    }

    /**
     * Admin switches show the real module states, not whatever a
     * previous session left in the per-player settings.
     */
    private void syncAdminSettings(Player player, String dialogId) {
        if (dialogId == null
                || !dialogId.contains(":admin_menu_")) return;
        if (!player.hasPermission("aura.admin")) return;
        context.dialogValues(player, "aura_dialogengine:admin_settings")
                .forEach((name, value) ->
                        engine.setSetting(player, name, value));
    }

    /**
     * Module switches in the admin dialogs apply to the core.
     * Other preview_* settings keep the engine's per-player value
     * until the lite exposes their config (recorded pendency);
     * they never close the dialog silently.
     */
    @EventHandler
    public void onSettingChange(DialogSettingChangeEvent event) {
        if (!event.getDialogId().contains(":admin_menu_")) return;
        context.dialogAction(event.getPlayer(),
                "admin_setting " + event.getName() + " "
                        + event.getNewValue());
    }

    /**
     * admin_input's apply button has no actions in its YAML (the
     * reference handled it in a listener): route it to the core,
     * which applies or explains, then returns to the admin tab.
     */
    @EventHandler
    public void onAdminInput(DialogClickEvent event) {
        if (!event.getDialogId().endsWith(":admin_input")) return;
        if (!"admin_apply".equals(event.getButtonId())) return;
        Player player = event.getPlayer();
        Map<String, String> values = event.getValues();
        String key = values.getOrDefault("admin_key", "");
        String value = event.getInputs()
                .getOrDefault("admin_value", "");
        String token = context.dialogAction(player,
                "admin_apply\n" + key + "\n" + value);
        ClickContext click = event.getContext();
        if (token != null && token.startsWith("open:")) {
            String next = token.substring("open:".length());
            syncAdminSettings(player, next);
            click.open(next, freshValues(player, next));
        } else if (token != null && token.equals("close")) {
            click.close();
        } else {
            click.stop();
        }
        event.setCancelled(true);
    }

    void disconnect() {
        org.bukkit.event.HandlerList.unregisterAll(this);
    }

    boolean isAvailable() {
        return engine != null;
    }

    String unavailableMessage() {
        return "§cO Dialog Engine nao esta disponivel. Confira o log do servidor.";
    }

    boolean isBedrockViewer(Player player) {
        return context.isBedrockPlayer(player);
    }

    /** Opens a dialog by id; Bedrock keeps the core form/menu path. */
    boolean openDialog(Player player, String dialogId) {
        if (player == null || dialogId == null || dialogId.isBlank()) return false;
        if (isBedrockViewer(player)) return false;
        syncAdminSettings(player, dialogId);
        return engine.open(player, dialogId,
                freshValues(player, dialogId));
    }

    /** Custom main dialog only; false lets the core ChestGUI open. */
    boolean openPlayerMain(Player player) {
        String id = context.config().getString("aura.main-dialog", "aura_dialogengine:player_main");
        return id != null && !id.isBlank() && openDialog(player, id);
    }

    /** Custom worlds dialog only; false lets the core menu open. */
    boolean openWorlds(Player player) {
        String id = context.config().getString("aura.worlds-dialog", "aura_dialogengine:worlds_dynamic");
        return id != null && !id.isBlank() && openDialog(player, id);
    }

    /** Standalone /dialog: custom dialog, else the core main menu. */
    boolean openPlayerMainOrCore(Player player) {
        return openPlayerMain(player) || context.openMenu(player, "menu");
    }

    /** Standalone /dialogmundos: custom dialog, else core worlds. */
    boolean openWorldsOrCore(Player player) {
        return openWorlds(player) || context.openMenu(player, "mundos");
    }

    boolean openAdminMenu(Player player) {
        if (!player.hasPermission("aura.admin")) return false;
        String id = context.config().getString("aura.admin-dialog", "aura_dialogengine:admin_menu_1");
        return openDialog(player, id);
    }
}
