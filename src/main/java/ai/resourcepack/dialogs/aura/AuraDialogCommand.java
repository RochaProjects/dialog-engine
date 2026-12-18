package ai.resourcepack.dialogs.aura;

import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import rocha.aura.api.extension.ExtensionCommand;

import java.util.List;

/** Standalone lite commands: /dialog [id], /dialogmundos, /dialogadmin. */
final class AuraDialogCommand implements ExtensionCommand {
    private final DialogEngineIntegration integration;
    private final String commandName;
    private final String action;

    AuraDialogCommand(DialogEngineIntegration integration, String commandName,
                      String action) {
        this.integration = integration;
        this.commandName = commandName;
        this.action = action;
    }

    @Override public String name() { return commandName; }
    @Override public boolean playerOnly() { return true; }
    @Override public List<String> aliases() {
        return action.equals("worlds") ? List.of("worldsdialog")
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
                        : integration.openPlayerMain(player);
                if (!opened) player.sendMessage(integration.unavailableMessage());
            }
            case "worlds" -> {
                if (!integration.openWorlds(player))
                    player.sendMessage(integration.unavailableMessage());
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
