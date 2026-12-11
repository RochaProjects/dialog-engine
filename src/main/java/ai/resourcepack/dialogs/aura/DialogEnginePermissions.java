package ai.resourcepack.dialogs.aura;

import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.PluginManager;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class DialogEnginePermissions {
    private static final Map<String, String> PERMISSIONS = Map.of(
            "dialogengine.list", "/de list",
            "dialogengine.open", "/de open",
            "dialogengine.open.others", "Open dialogs for another player",
            "dialogengine.info", "/de info",
            "dialogengine.edit", "/de edit",
            "dialogengine.pack", "/de pack",
            "dialogengine.reload", "/de reload",
            "dialogengine.pack.notify", "Resource pack failure notifications",
            "dialogengine.samples", "Open sample dialogs",
            "dialogengine.shaders", "Drawn-dialog shader notifications"
    );

    private final Map<String, Permission> registered = new LinkedHashMap<>();

    void register(PluginManager manager) {
        for (Map.Entry<String, String> entry : PERMISSIONS.entrySet()) {
            addIfMissing(manager, new Permission(entry.getKey(), entry.getValue(), PermissionDefault.OP));
        }
        Permission admin = new Permission("dialogengine.admin",
                "Parent permission for all Dialog Engine administration nodes", PermissionDefault.OP);
        PERMISSIONS.keySet().forEach(node -> admin.getChildren().put(node, true));
        addIfMissing(manager, admin);
    }

    void unregister(PluginManager manager) {
        List<Permission> values = new ArrayList<>(registered.values());
        for (int i = values.size() - 1; i >= 0; i--) {
            Permission permission = values.get(i);
            if (manager.getPermission(permission.getName()) == permission) {
                manager.removePermission(permission);
            }
        }
        registered.clear();
    }

    private void addIfMissing(PluginManager manager, Permission permission) {
        if (manager.getPermission(permission.getName()) != null) return;
        manager.addPermission(permission);
        registered.put(permission.getName(), permission);
    }
}
