package ai.resourcepack.dialogs.aura;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import rocha.aura.api.extension.ExtensionCommand;

import java.util.List;

/**
 * Lite commands, reference routes: nested menu:dialog (the /menu
 * custom menu) and gui:mundos (NPC worlds selector), plus standalone
 * /dialog [id], /dialogmundos, /dialogadmin. A nested route returns
 * false without messaging when the dialog did not open, so the core
 * ChestGUI/form fallback takes over silently.
 */
final class AuraDialogCommand implements ExtensionCommand {
    private final DialogEngineIntegration integration;
    private final String commandName;
    private final String parent;
    private final String action;

    AuraDialogCommand(DialogEngineIntegration integration, String commandName,
                      String action) {
        this(integration, commandName, "", action);
    }

    AuraDialogCommand(DialogEngineIntegration integration, String commandName,
                      String parent, String action) {
        this.integration = integration;
        this.commandName = commandName;
        this.parent = parent;
        this.action = action;
    }

    @Override public String name() { return commandName; }
    @Override public String parentCommand() { return parent; }
    @Override public boolean playerOnly() { return true; }
    @Override public List<String> aliases() {
        return parent.isEmpty() && action.equals("worlds")
                ? List.of("worldsdialog")
                : action.equals("admin") ? List.of("adminui") : List.of();
    }
    @Override public String description() {
        return switch (action) {
            case "worlds" -> "Abre o seletor de dimensoes.";
            case "admin" -> "Abre o painel do Dialog Engine.";
            default -> "Abre um dialogo pelo Dialog Engine.";
        };
    }

    @Override
    public boolean execute(CommandSender sender, String label, String[] args) {
        if (!(sender instanceof Player player)) return true;
        switch (action) {
            case "menu" -> {
                boolean opened = args.length > 0
                        ? integration.openDialog(player, args[0])
                        : parent.isEmpty()
                            ? integration.openPlayerMainOrCore(player)
                            : integration.openPlayerMain(player);
                if (!opened && parent.isEmpty())
                    player.sendMessage(integration.unavailableMessage());
                return opened;
            }
            case "worlds" -> {
                boolean opened = parent.isEmpty()
                    ? integration.openWorldsOrCore(player)
                    : integration.openWorlds(player);
                if (!opened && parent.isEmpty())
                    player.sendMessage(integration.unavailableMessage());
                return opened;
            }
            case "admin" -> {
                if (!isAdmin(player)) {
                    player.sendMessage("§cSem permissao.");
                    return true;
                }
                if (!integration.openAdminMenu(player))
                    player.sendMessage(integration.unavailableMessage());
            }
            default -> player.sendMessage("§cAcao de dialogo desconhecida.");
        }
        return true;
    }

    private static boolean isAdmin(Player player) {
        return player.isOp() || player.hasPermission("aura.admin");
    }
}
