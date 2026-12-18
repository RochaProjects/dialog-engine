package ai.resourcepack.dialogs.aura;

import ai.resourcepack.common.scheduler.Tasks;
import ai.resourcepack.common.shader.SiblingPacks;
import ai.resourcepack.dialogs.api.DialogEngine;
import ai.resourcepack.dialogs.core.Engine;
import ai.resourcepack.dialogs.core.command.AdminCommand;
import ai.resourcepack.dialogs.core.drawn.DrawnPack;
import org.bukkit.command.CommandSender;
import rocha.aura.api.extension.AuraExtension;
import rocha.aura.api.extension.ExtensionCommand;
import rocha.aura.api.extension.ExtensionContext;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.HandlerList;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.event.server.PluginEnableEvent;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.function.Supplier;

public final class DialogEngineExtension implements AuraExtension, Listener {
    private static final String NAMESPACE = "aura_dialogengine";
    private static final List<String> SAMPLE_DIALOGS = List.of("index.yml", "welcome.yml", "rules.yml",
            "shop.yml", "kits.yml", "warps.yml", "players.yml", "profile.yml", "report.yml",
            "settings.yml", "drawn.yml");

    private ExtensionContext context;
    private Engine engine;
    private DialogEngineIntegration integration;
    private AdminCommand adminCommand;
    private Object papiExpansion;
    private Predicate<UUID> packIdentity;
    private Supplier<Map<String, String>> shaderOffer;
    private BiPredicate<UUID, String> packCarry;
    private Runnable siblingChangeListener;
    private final DialogEnginePermissions permissions = new DialogEnginePermissions();

    @Override
    public void onEnable(ExtensionContext context) throws Exception {
        this.context = context;
        if (Bukkit.getPluginManager().getPlugin("DialogEngine") != null) {
            context.logger().warning("A standalone DialogEngine plugin is also present. Remove it after migrating its data to avoid duplicate runtimes and resource packs.");
        }
        migrateLegacyData();
        installBundledFiles();

        ai.resourcepack.dialogruntime.DialogHost.configure(context.logger(), "",
                ai.resourcepack.dialogs.core.drawn.DrawnRuntime::headsSupported,
                () -> org.bukkit.attribute.Attribute.MAX_HEALTH);
        engine = new Engine(context.plugin(), context.dataFolder(), context::config,
                context::reloadConfig, context.extensionVersion());
        String clickRoute = engine.listenForClicks();
        if (clickRoute == null) throw new IllegalStateException("Dialog Engine requires Paper 1.21.10 or newer.");
        engine.installDrawn(context.plugin(), NAMESPACE, getClass().getClassLoader(),
                context.extensionName() + " " + context.extensionVersion());
        engine.load();
        DialogEngine.set(engine);
        permissions.register(Bukkit.getPluginManager());

        integration = new DialogEngineIntegration(context, engine);
        integration.connect();
        registerCommands();
        context.registerModule(new DialogEngineModule(integration));
        Bukkit.getPluginManager().registerEvents(this, context.plugin());
        registerPackHooks();
        registerPlaceholderExpansion();
        context.logger().info("Dialog Engine Aura extension enabled: " + engine.ids().size()
                + " dialogs, clicks through " + engine.route() + ".");
    }

    private void registerPlaceholderExpansion() {
        if (!Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) return;
        try {
            Class<?> expansionClass = getClass().getClassLoader()
                    .loadClass("ai.resourcepack.dialogs.core.placeholder.PapiExpansion");
            papiExpansion = expansionClass.getMethod("registerExpansion", Plugin.class, Engine.class, String.class)
                    .invoke(null, context.plugin(), engine, context.extensionVersion());
            if (papiExpansion != null) context.logger().info("Dialog Engine registered its PlaceholderAPI expansion.");
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            context.logger().warning("Could not register the Dialog Engine PlaceholderAPI expansion: " + e.getMessage());
        }
    }

    private void unregisterPlaceholderExpansion() {
        if (papiExpansion == null) return;
        try {
            papiExpansion.getClass().getMethod("unregister").invoke(papiExpansion);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            context.logger().warning("Could not unregister the Dialog Engine PlaceholderAPI expansion: " + e.getMessage());
        } finally {
            papiExpansion = null;
        }
    }

    private void registerCommands() {
        // Reference routes: nested menu:dialog is the /menu custom
        // menu (priority over the core ChestGUI fallback) and
        // gui:mundos is the NPC worlds selector. Standalone
        // /dialog and /dialogmundos stay for direct use.
        context.registerCommand(new AuraDialogCommand(integration, "dialog", "menu", "menu"));
        context.registerCommand(new AuraDialogCommand(integration, "mundos", "gui", "worlds"));
        context.registerCommand(new AuraDialogCommand(integration, "dialog", "menu"));
        context.registerCommand(new AuraDialogCommand(integration, "dialogmundos", "worlds"));
        context.registerCommand(new AuraDialogCommand(integration, "dialogadmin", "admin"));
        context.registerCommand(new EngineAdminExtensionCommand());
        context.registerCommand(new DrawnClickExtensionCommand());
    }

    private void registerPackHooks() {
        packIdentity = DrawnPack::isPack;
        shaderOffer = engine.drawnPack::ownShaders;
        packCarry = (id, plugin) -> engine.drawnPack.carries(plugin);
        siblingChangeListener = () -> Tasks.global(context.plugin(), () -> {
            if (context.plugin().isEnabled() && engine != null) engine.drawnPack.siblingsChanged();
        });
        SiblingPacks.register(context.plugin(), packIdentity);
        SiblingPacks.offer(context.plugin(), shaderOffer);
        SiblingPacks.carry(context.plugin(), packCarry);
        SiblingPacks.listen(context.plugin(), siblingChangeListener);
        engine.drawnPack.watchLater(20L * 20);
    }

    private void unregisterPackHooks() {
        var services = Bukkit.getServicesManager();
        if (packIdentity != null) services.unregister(packIdentity);
        if (shaderOffer != null) services.unregister(shaderOffer);
        if (packCarry != null) services.unregister(packCarry);
        if (siblingChangeListener != null) services.unregister(siblingChangeListener);
        packIdentity = null;
        shaderOffer = null;
        packCarry = null;
        siblingChangeListener = null;
    }

    private void installBundledFiles() throws IOException {
        File root = context.dataFolder();
        Files.createDirectories(root.toPath());
        File configFile = new File(root, "config.yml");
        boolean newConfig = !configFile.exists();
        copyIfMissing("config.yml", configFile);
        context.reloadConfig();
        File legacyRoot = new File(context.plugin().getDataFolder().getParentFile(), "DialogEngine");
        if (newConfig) migrateLegacyConfig(new File(legacyRoot, "config.yml"));
        upgradeConfig();

        File adminInput = new File(root, "dialogs/" + NAMESPACE + "/admin_input.yml");
        copyIfMissing("dialogs/" + NAMESPACE + "/admin_input.yml", adminInput);

        if (context.config().getBoolean("samples", true)) {
            File samples = new File(root, "dialogs/samples");
            if (!samples.exists()) {
                for (String name : SAMPLE_DIALOGS) {
                    copyIfMissing("dialogs/samples/" + name, new File(samples, name));
                }
            }
            File drawnSamples = new File(root, "drawn/samples");
            if (!drawnSamples.exists()) {
                copyDrawnSamples();
                copyIfMissing("dialogs/samples/drawn.yml", new File(samples, "drawn.yml"));
            } else {
                refreshDrawnSamples(drawnSamples);
            }
        }
        copyBundled("AI-GUIDE.md", new File(root, "AI-GUIDE.md"));
    }

    private void upgradeConfig() {
        var config = context.config();
        int version = config.getInt("config-version", 1);
        boolean changed = false;
        if (version < 2 && config.getString("default-after", "").equalsIgnoreCase("wait")) {
            config.set("default-after", "seamless");
            changed = true;
        }
        if (version < 3) {
            if (config.getConfigurationSection("shaders") == null) {
                config.set("shaders.merge", true);
                config.set("shaders.notify-players", true);
            }
            config.set("config-version", 3);
            changed = true;
        }
        if (changed) context.saveConfig();
    }

    private void migrateLegacyConfig(File legacyConfig) throws IOException {
        if (!legacyConfig.isFile()) return;
        YamlConfiguration previous = YamlConfiguration.loadConfiguration(legacyConfig);
        for (String key : previous.getKeys(true)) {
            if (previous.get(key) instanceof ConfigurationSection) continue;
            if (key.equals("update-check") || key.equals("telemetry")) continue;
            context.config().set(key, previous.get(key));
        }
        context.config().set("pack.send", false);
        context.saveConfig();
        context.logger().info("Imported Dialog Engine settings from " + legacyConfig + ".");
    }

    private void migrateLegacyData() throws IOException {
        File legacyRoot = new File(context.plugin().getDataFolder().getParentFile(), "DialogEngine");
        if (!legacyRoot.isDirectory()) return;
        for (String folder : List.of("dialogs", "drawn", "item-packs")) {
            File source = new File(legacyRoot, folder);
            if (source.isDirectory()) copyMissingTree(source.toPath(), new File(context.dataFolder(), folder).toPath());
        }
        context.logger().info("Copied existing Dialog Engine data into the Aura extension folder without overwriting files.");
    }

    private static void copyMissingTree(java.nio.file.Path source, java.nio.file.Path destination) throws IOException {
        try (var paths = Files.walk(source)) {
            for (java.nio.file.Path path : paths.toList()) {
                if (Files.isSymbolicLink(path)) continue;
                java.nio.file.Path relative = source.relativize(path);
                java.nio.file.Path target = destination.resolve(relative).normalize();
                if (!target.startsWith(destination.normalize())) continue;
                if (Files.isDirectory(path)) {
                    Files.createDirectories(target);
                } else if (Files.isRegularFile(path) && !Files.exists(target)) {
                    Files.createDirectories(target.getParent());
                    Files.copy(path, target);
                }
            }
        }
    }

    private void copyDrawnSamples() throws IOException {
        for (String resource : sampleDrawnFiles()) {
            copyIfMissing(resource, new File(context.dataFolder(), resource));
        }
    }

    private List<String> sampleDrawnFiles() throws IOException {
        try (InputStream input = getClass().getClassLoader().getResourceAsStream("drawn/samples/files.txt")) {
            if (input == null) throw new IOException("Bundled drawn sample manifest is missing.");
            return new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
                    .lines().map(String::trim).filter(line -> !line.isEmpty())
                    .map(line -> "drawn/samples/" + line.replace('\\', '/')).toList();
        }
    }

    private void refreshDrawnSamples(File root) throws IOException {
        String prefix = "drawn/samples/";
        List<String> files = sampleDrawnFiles().stream().map(path -> path.substring(prefix.length())).toList();
        List<String> names = files.stream().filter(path -> path.contains("/"))
                .map(path -> path.substring(0, path.indexOf('/'))).distinct().sorted().toList();
        for (String name : names) {
            File directory = new File(root, name);
            try (InputStream yaml = getClass().getClassLoader()
                    .getResourceAsStream(prefix + name + "/dialog.yml");
                 InputStream built = getClass().getClassLoader()
                         .getResourceAsStream(prefix + name + "/dialogs.json")) {
                if (yaml == null || built == null || !directory.isDirectory()) continue;
                String bundledYaml = new String(yaml.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
                        .replace("\r\n", "\n");
                java.nio.file.Path diskYaml = new File(directory, "dialog.yml").toPath();
                if (!Files.isRegularFile(diskYaml)
                        || !Files.readString(diskYaml, java.nio.charset.StandardCharsets.UTF_8)
                        .replace("\r\n", "\n").equals(bundledYaml)) continue;
                byte[] bundledDrawing = built.readAllBytes();
                java.nio.file.Path diskDrawing = new File(directory, "dialogs.json").toPath();
                if (Files.isRegularFile(diskDrawing)
                        && java.util.Arrays.equals(Files.readAllBytes(diskDrawing), bundledDrawing)) continue;

                deleteTree(directory.toPath().resolve("pack"));
                for (String file : files) {
                    if (file.startsWith(name + "/")) {
                        copyBundled(prefix + file, new File(root, file));
                    }
                }
                context.logger().info("Updated the unedited drawn sample " + name + ".");
            } catch (IOException e) {
                context.logger().warning("Could not update drawn sample " + name + ": " + e.getMessage());
            }
        }
    }

    private static void deleteTree(java.nio.file.Path path) throws IOException {
        if (!Files.exists(path)) return;
        try (var entries = Files.walk(path)) {
            for (java.nio.file.Path entry : entries.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(entry);
            }
        }
    }

    private void copyIfMissing(String resource, File target) throws IOException {
        if (target.isFile()) return;
        copyBundled(resource, target);
    }

    private void copyBundled(String resource, File target) throws IOException {
        try (InputStream input = getClass().getClassLoader().getResourceAsStream(resource)) {
            if (input == null) throw new IOException("Bundled resource is missing: " + resource);
            Files.createDirectories(target.toPath().getParent());
            Files.copy(input, target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }

    @Override
    public void onDisable(ExtensionContext context) {
        HandlerList.unregisterAll(this);
        unregisterPlaceholderExpansion();
        unregisterPackHooks();
        permissions.unregister(Bukkit.getPluginManager());
        if (integration != null) integration.disconnect();
        if (engine != null) {
            try {
                engine.shutdown();
            } finally {
                DialogEngine.set(null);
            }
        }
        integration = null;
        engine = null;
        this.context = null;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (engine != null) engine.sendDrawnPack(event.getPlayer());
    }

    @EventHandler
    public void onPackStatus(PlayerResourcePackStatusEvent event) {
        if (engine != null) engine.packStatus(event.getPlayer(), event.getID(), event.getStatus().name());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        if (engine != null && event.getLoginResult() == AsyncPlayerPreLoginEvent.Result.ALLOWED) {
            engine.quick.prepare(event.getUniqueId(), event.getName());
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        if (engine != null) engine.forget(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (engine != null && event.getPlayer() instanceof Player player) engine.otherScreen(player);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        if (engine != null) engine.otherScreen(event.getEntity());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldChange(PlayerChangedWorldEvent event) {
        if (engine != null) engine.otherScreen(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        if (engine != null && event.getTo() != null && event.getFrom().getWorld() != event.getTo().getWorld()) {
            engine.otherScreen(event.getPlayer());
        }
    }

    @EventHandler
    public void onPluginDisable(PluginDisableEvent event) {
        if (event.getPlugin().getName().equalsIgnoreCase("PlaceholderAPI")) {
            unregisterPlaceholderExpansion();
        }
        if (engine != null && event.getPlugin() != context.plugin()) engine.unregister(event.getPlugin());
    }

    @EventHandler
    public void onPluginEnable(PluginEnableEvent event) {
        if (event.getPlugin().getName().equalsIgnoreCase("PlaceholderAPI") && papiExpansion == null) {
            registerPlaceholderExpansion();
        }
    }

    private final class EngineAdminExtensionCommand implements ExtensionCommand {
        @Override public String name() { return "dialogengine"; }
        @Override public List<String> aliases() { return List.of("de", "dialogs"); }
        @Override public String description() { return "Administra os dialogos instalados."; }

        @Override
        public boolean execute(CommandSender sender, String label, String[] args) {
            adminCommand = adminCommand == null ? new AdminCommand(engine) : adminCommand;
            adminCommand.onCommand(sender, null, label, args);
            return true;
        }

        @Override
        public List<String> tabComplete(CommandSender sender, String label, String[] args) {
            adminCommand = adminCommand == null ? new AdminCommand(engine) : adminCommand;
            return adminCommand.onTabComplete(sender, null, label, args);
        }
    }

    private final class DrawnClickExtensionCommand implements ExtensionCommand {
        @Override public String name() { return "dialogclick"; }
        // Member-recognizable click route: the lite core declares this
        // node default true and grants it to Member, so a non-OP player
        // can press drawn-dialog buttons. The extension must not register
        // it here (DialogEnginePermissions only registers OP-default
        // dialogengine.* admin nodes), or the OP default would win.
        @Override public String permission() { return "aura.command.dialogclick"; }
        @Override public boolean playerOnly() { return true; }
        @Override public String description() { return "Processa cliques em dialogos desenhados."; }

        @Override
        public boolean execute(CommandSender sender, String label, String[] args) {
            if (sender instanceof Player player) engine.drawnClick(player, args);
            return true;
        }
    }
}
