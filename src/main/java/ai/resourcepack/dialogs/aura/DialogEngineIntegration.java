package ai.resourcepack.dialogs.aura;

import ai.resourcepack.dialogs.core.Engine;
import org.bukkit.entity.Player;
import rocha.aura.api.extension.ExtensionContext;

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
 * - /dialog [id] opens a dialog (default: aura.main-dialog config);
 * - /dialogmundos opens the core "mundos" menu through the lite API
 *   (ChestGUI on Java, form on Bedrock), or aura.worlds-dialog when
 *   that dialog exists;
 * - /dialogadmin opens aura.admin-dialog for admins.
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
        context.logger().info("Dialog Engine lite integration: "
                + engine.ids().size() + " dialogs loaded.");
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
        return engine.open(player, dialogId, Map.of(
                "player", player.getName(),
                "language", context.activeLanguage()));
    }

    boolean openPlayerMain(Player player) {
        String id = context.config().getString("aura.main-dialog", "samples:index");
        if (openDialog(player, id)) return true;
        return context.openMenu(player, "menu");
    }

    boolean openWorlds(Player player) {
        String id = context.config().getString("aura.worlds-dialog", "");
        if (!id.isBlank() && openDialog(player, id)) return true;
        return context.openMenu(player, "mundos");
    }

    boolean openAdminMenu(Player player) {
        String id = context.config().getString("aura.admin-dialog", "samples:index");
        return openDialog(player, id);
    }
}
