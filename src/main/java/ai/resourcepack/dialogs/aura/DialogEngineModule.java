package ai.resourcepack.dialogs.aura;

import com.rogih.kingdoms.extensions.api.AuraExtensionContext;
import com.rogih.kingdoms.extensions.api.AuraExtensionModule;
import com.rogih.kingdoms.extensions.api.AuraExtensionScreen;
import com.rogih.kingdoms.extensions.api.AuraUiField;
import com.rogih.kingdoms.extensions.api.AuraUiSubmitContext;
import org.bukkit.entity.Player;

import java.util.List;

final class DialogEngineModule implements AuraExtensionModule {
    private final DialogEngineIntegration integration;

    DialogEngineModule(DialogEngineIntegration integration) {
        this.integration = integration;
    }

    @Override public String id() { return "dialogengine"; }
    @Override public String title() { return "Dialog Engine"; }
    @Override public String description() { return "Diálogos nativos e desenhados do AuraEssentials."; }
    @Override public String iconKey() { return "globe"; }
    @Override public boolean adminOnly() { return true; }

    @Override
    public AuraExtensionScreen buildScreen(Player player, boolean adminViewer, AuraExtensionContext context) {
        return AuraExtensionScreen.of(title(), context.extensionName(), false, List.of(
                AuraUiField.label(integration.isAvailable()
                        ? "Runtime integrado ativo; os diálogos estão carregados."
                        : integration.unavailableMessage()),
                AuraUiField.button("open_admin", "Testar painel ADMIN", "/dialogadmin"),
                AuraUiField.button("open_worlds", "Testar seletor de mundos", "/dialogmundos")
        ));
    }

    @Override
    public void handleSubmit(AuraUiSubmitContext submit) {
        if (!submit.adminViewer()) return;
        if (submit.actionIs("open_admin")) integration.openAdminMenu(submit.player());
        else if (submit.actionIs("open_worlds")) integration.openWorlds(submit.player());
    }
}
