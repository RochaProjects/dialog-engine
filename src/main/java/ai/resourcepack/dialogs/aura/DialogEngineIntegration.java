package ai.resourcepack.dialogs.aura;

import ai.resourcepack.dialogs.core.Engine;
import org.bukkit.entity.Player;
import rocha.aura.api.extension.ExtensionContext;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Lite integration (rewrite-lite branch).
 *
 * The reference integration (main branch) is wired straight into the
 * old AuraEssentials managers: it builds the player menu, the worlds
 * selector and the admin panel as dialogs from live core data,
 * registers an extra resource pack with the pack manager and falls
 * back to native Bedrock forms. None of those internals exist in the
 * lite public API yet, so this branch keeps the part that works
 * honestly today:
 *
 * - the engine loads and opens YAML/drawn dialogs on Java;
 * - /menu (nested route menu:dialog) opens the custom main dialog
 *   (aura.main-dialog) with priority over the core ChestGUI, which
 *   stays as fallback when this returns false;
 * - NPC "gui mundos" (nested route gui:mundos) opens the custom
 *   worlds dialog (aura.worlds-dialog) on Java; blank config means
 *   no custom selector and the core menu opens instead;
 * - /dialog [id], /dialogmundos and /dialogadmin stay standalone;
 * - Bedrock never opens a dialog here: the core form (or vanilla
 *   dialog without Floodgate) owns Bedrock, so openDialog is false.
 *
 * Rebuilding the reference screens as dialogs needs lite API surface
 * that does not exist yet (live menu/world/admin data + extra pack
 * registration). That is a design decision for the owner, recorded
 * in docs/LITE.md; it is not faked here.
 */
final class DialogEngineIntegration {
    private final ExtensionContext context;
    private final Engine engine;

    DialogEngineIntegration(ExtensionContext context, Engine engine) {
        this.context = context;
        this.engine = engine;
    }

    void connect() {
        // Delivery layer: every [dialogengine:*] action the drawn
        // dialogs reference gets a handler, and open() feeds real
        // values from the core (DialogBridge via ExtensionContext).
        // UI/drawings untouched.
        engine.registerAction(context.plugin(), "dialogengine:player",
                (click, argument) -> dispatch(click.viewer(), argument));
        engine.registerAction(context.plugin(), "dialogengine:world",
                (click, argument) -> dispatch(click.viewer(),
                        "world " + argument));
        engine.registerAction(context.plugin(), "dialogengine:page",
                (click, argument) -> openDialog(click.viewer(),
                        click.dialogId()));
        engine.registerAction(context.plugin(), "dialogengine:refresh",
                (click, argument) -> openDialog(click.viewer(),
                        click.dialogId()));
        engine.registerAction(context.plugin(), "dialogengine:admin_tab",
                (click, argument) -> {
                    if (click.viewer().hasPermission("aura.admin"))
                        openDialog(click.viewer(),
                                "aura_dialogengine:" + argument.trim());
                });
        engine.registerAction(context.plugin(), "dialogengine:admin_edit",
                (click, argument) -> {
                    if (click.viewer().hasPermission("aura.admin"))
                        click.viewer().sendMessage(
                                "§eEdite pelo painel/config: " + argument);
                });
        context.logger().info("Dialog Engine lite integration: "
                + engine.ids().size() + " dialogs loaded, providers on.");
    }

    private void dispatch(Player player, String op) {
        String next = context.dialogAction(player, op == null ? "" : op);
        if (next != null && !next.isBlank()) openDialog(player, next);
    }

    void disconnect() {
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
        Map<String, String> values = new LinkedHashMap<>(
                context.dialogValues(player, dialogId));
        values.put("player", player.getName());
        values.put("language", context.activeLanguage());
        return engine.open(player, dialogId, values);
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
