package ai.resourcepack.dialogs.aura;

import org.bukkit.entity.Player;
import rocha.aura.api.extension.ExtensionModule;

/** Admin card for the extension; opening it opens the Lite admin menu. */
final class DialogEngineModule implements ExtensionModule {
    private final DialogEngineIntegration integration;

    DialogEngineModule(DialogEngineIntegration integration) {
        this.integration = integration;
    }

    @Override public String id() { return "dialogengine"; }
    @Override public String title() { return "Dialog Engine"; }
    @Override public String description() {
        return "Dialogos nativos e desenhados do AuraEssentials.";
    }
    @Override public String iconKey() { return "globe"; }
    @Override public boolean adminOnly() { return true; }
    @Override public void open(Player player) {
        integration.openAdminMenu(player);
    }
}
