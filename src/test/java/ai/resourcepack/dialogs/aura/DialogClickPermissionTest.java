package ai.resourcepack.dialogs.aura;

import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Member (non-OP) must be able to press drawn-dialog buttons: /dialogclick
 * declares the node the lite core grants to Member, while the admin
 * dialogengine/de/dialogs surface stays OP-default and gains no
 * member-level default.
 */
class DialogClickPermissionTest {

    @Test
    void dialogClickDeclaresMemberPermission() throws Exception {
        Object command = extensionCommand("DrawnClickExtensionCommand");

        assertEquals("dialogclick", invoke(command, "name"));
        assertEquals("aura.command.dialogclick", invoke(command, "permission"));
        assertEquals(Boolean.TRUE, invoke(command, "playerOnly"));
    }

    @Test
    void adminCommandDeclaresNoMemberPermission() throws Exception {
        Object command = extensionCommand("EngineAdminExtensionCommand");

        assertEquals("dialogengine", invoke(command, "name"));
        assertEquals(List.of("de", "dialogs"), invoke(command, "aliases"));
        // No member node on the admin command: AdminCommand gates each
        // subcommand on dialogengine.* (OP-default, checked below).
        assertEquals("", invoke(command, "permission"));
    }

    @Test
    void registeredPermissionsStayOpDefaultAndSkipDialogClick() {
        Map<String, Permission> registered = new LinkedHashMap<>();
        PluginManager manager = fakePluginManager(registered);

        new DialogEnginePermissions().register(manager);

        // The lite core owns aura.command.dialogclick (default true for
        // Member); registering it here as OP would break non-OP clicks.
        assertFalse(registered.containsKey("aura.command.dialogclick"),
                "extension must not register the member click node");
        assertNotNull(registered.get("dialogengine.admin"));
        assertFalse(registered.isEmpty());
        for (Permission permission : registered.values()) {
            assertTrue(permission.getName().startsWith("dialogengine."),
                    permission.getName());
            assertEquals(PermissionDefault.OP, permission.getDefault(),
                    permission.getName() + " must stay OP-default, not member");
        }
    }

    // The command classes are private inner classes of the extension and
    // implement the lite API, which is compileOnly and absent from the
    // test classpath, so they are built and read reflectively.
    private static Object extensionCommand(String simpleName) throws Exception {
        DialogEngineExtension extension = new DialogEngineExtension();
        Class<?> type = Class.forName(
                "ai.resourcepack.dialogs.aura.DialogEngineExtension$" + simpleName);
        var constructor = type.getDeclaredConstructor(DialogEngineExtension.class);
        constructor.setAccessible(true);
        return constructor.newInstance(extension);
    }

    private static Object invoke(Object command, String method) throws Exception {
        var accessor = command.getClass().getMethod(method);
        accessor.setAccessible(true);
        return accessor.invoke(command);
    }

    private static PluginManager fakePluginManager(Map<String, Permission> registered) {
        return (PluginManager) Proxy.newProxyInstance(
                DialogClickPermissionTest.class.getClassLoader(),
                new Class<?>[]{PluginManager.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getPermission" -> registered.get((String) args[0]);
                    case "addPermission" -> {
                        Permission permission = (Permission) args[0];
                        registered.put(permission.getName(), permission);
                        yield null;
                    }
                    case "removePermission" -> {
                        registered.remove(((Permission) args[0]).getName());
                        yield null;
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }
}
