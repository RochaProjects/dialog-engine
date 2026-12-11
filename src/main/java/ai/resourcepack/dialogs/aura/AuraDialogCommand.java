package ai.resourcepack.dialogs.aura;

import com.rogih.kingdoms.extensions.api.AuraCommandContext;
import com.rogih.kingdoms.extensions.api.AuraExtensionCommand;
import com.rogih.kingdoms.extensions.api.AuraExtensionContext;
import com.rogih.kingdoms.managers.GuiMenuManager;
import com.rogih.kingdoms.managers.JavaModBridgeManager;
import org.bukkit.entity.Player;

import java.util.List;

final class AuraDialogCommand implements AuraExtensionCommand {
    private final DialogEngineIntegration integration;
    private final String commandName;
    private final String parent;
    private final String action;

    AuraDialogCommand(DialogEngineIntegration integration, String commandName, String parent, String action) {
        this.integration = integration;
        this.commandName = commandName;
        this.parent = parent;
        this.action = action;
    }

    @Override public String name() { return commandName; }
    @Override public String parentCommand() { return parent; }
    @Override public boolean playerOnly() { return true; }
    @Override public List<String> aliases() {
        return action.equals("worlds") && parent.isEmpty() ? List.of("worldsdialog")
                : action.equals("admin") ? List.of("adminui") : List.of();
    }

    @Override
    public String description(AuraExtensionContext context) {
        return switch (action) {
            case "worlds" -> "Abre o seletor de dimensões pelo Dialog Engine integrado.";
            case "admin" -> "Abre o painel administrativo do Dialog Engine integrado.";
            default -> "Abre o menu Aura pelo Dialog Engine integrado.";
        };
    }

    @Override
    public boolean execute(AuraCommandContext command) {
        Player player = command.player();
        if (player == null) return true;
        var aura = command.plugin();
        boolean bedrock = integration.isBedrockViewer(player);
        switch (action) {
            case "menu" -> {
                boolean opened = bedrock
                        ? integration.openBedrockPlayerMenu(player)
                        : integration.isAvailable() && integration.openPlayerMain(player);
                if (!opened) {
                    player.sendMessage(integration.unavailableMessage());
                }
            }
            case "worlds" -> {
                boolean mod = aura.getJavaModBridgeManager() != null
                        && aura.getJavaModBridgeManager().isModClient(player);
                if (bedrock) {
                    if (!integration.openBedrockWorldsMenu(player)) {
                        player.sendMessage(integration.unavailableMessage());
                    }
                } else if (mod) {
                    GuiMenuManager menus = aura.getGuiMenuManager();
                    if (menus == null || !menus.openMenu(player, "mundos")) {
                        player.sendMessage(aura.tr("general.command_unavailable"));
                    }
                } else if (!integration.isAvailable() || !integration.openWorlds(player)) {
                    player.sendMessage(integration.unavailableMessage());
                }
            }
            case "admin" -> {
                if (!isAdmin(player)) {
                    command.sender().sendMessage(command.extensionContext().tr("general.no_permission"));
                    return true;
                }
                if (bedrock && !integration.bedrockUsesDrawnUi()) {
                    integration.openNativeBedrockForm(player, forms -> forms.openAdminHomeMenu(player));
                } else if (!integration.isAvailable() || !integration.openAdminMenu(player)) {
                    command.sender().sendMessage(aura.tr(bedrock
                            ? "menu.admin_dialog_unavailable_bedrock"
                            : "menu.admin_dialog_unavailable_java"));
                }
            }
            default -> command.sender().sendMessage("§cAção de diálogo Aura desconhecida.");
        }
        return true;
    }

    @Override public List<String> tabComplete(AuraCommandContext command) { return List.of(); }

    private static boolean isAdmin(Player player) {
        return player.isOp() || player.hasPermission("kingdoms.admin")
                || player.getScoreboardTags().contains("OP");
    }
}
