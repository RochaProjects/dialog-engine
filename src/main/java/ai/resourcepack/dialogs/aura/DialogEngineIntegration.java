package ai.resourcepack.dialogs.aura;

import ai.resourcepack.dialogs.api.DialogEngine;
import ai.resourcepack.dialogs.api.DialogEngineAPI;
import com.rogih.kingdoms.extensions.api.AuraExtensionContext;
import com.rogih.kingdoms.Main;
import com.rogih.kingdoms.managers.JavaResourcePackManager;
import com.rogih.kingdoms.managers.BedrockFormsManager;
import com.rogih.kingdoms.managers.GuiMenuManager;
import com.rogih.kingdoms.managers.WorldManager;
import com.rogih.kingdoms.managers.WorldProfileManager;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.EventExecutor;
import org.bukkit.event.Listener;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

final class DialogEngineIntegration {
    private static final String NAMESPACE = "aura_dialogengine";
    private static final String WORLDS_ID = NAMESPACE + ":worlds_dynamic";
    private static final String ADMIN_MENU_ID = NAMESPACE + ":admin_menu_1";

    private final AuraExtensionContext context;
    private final Main plugin;
    private Object api;
    private ClassLoader engineLoader;
    private Object drawnPack;
    private Method drawnPackPresent;
    private Method drawnPackUrl;
    private Method drawnPackUpload;
    private Method drawnPackServe;
    private java.lang.reflect.Field drawnPackSha1;
    private java.lang.reflect.Field drawnPackHosted;
    private java.lang.reflect.Field drawnPackFailed;
    private UUID drawnPackId;
    private volatile JavaResourcePackManager.AdditionalPack cachedDialogPack;
    private BukkitTask packRefreshTask;
    private String lastPackState = "";
    private String uploadRequestedHash = "";
    private String fallbackServedHash = "";
    private boolean connectionFailed;
    private final Listener settingsListener = new Listener() {};
    private final Map<UUID, PendingDialogOpen> pendingDialogOpens = new LinkedHashMap<>();
    private final Map<String, List<String>> adminSettingsByDialog = new LinkedHashMap<>();
    private final Map<String, String> adminSettingAliases = new LinkedHashMap<>();
    private final Map<UUID, String> selectedAdminCargo = new LinkedHashMap<>();
    private BukkitTask pendingDialogTask;

    private static final class PendingDialogOpen {
        private final String dialogId;
        private final Map<String, String> values;
        private final long deadline;
        private int attempts;
        private boolean sending;

        private PendingDialogOpen(String dialogId, Map<String, String> values, long deadline) {
            this.dialogId = dialogId;
            this.values = Map.copyOf(values);
            this.deadline = deadline;
        }
    }

    DialogEngineIntegration(AuraExtensionContext context) {
        this.context = context;
        this.plugin = context.plugin();
    }

    void connect() {
        if (api != null) return;
        try {
            engineLoader = getClass().getClassLoader();
            api = DialogEngine.api();
            registerDialogPack();
            registerActions();
            loadAdminSettingGroups();
            ((DialogEngineAPI) api).reload();
            connectionFailed = false;
            context.logger().info("Aura dialog integration connected; player and world dialogs are ready.");
        } catch (ReflectiveOperationException | IOException | RuntimeException | LinkageError ex) {
            api = null;
            connectionFailed = true;
            context.logger().warning("Aura dialog integration failed: " + rootMessage(ex));
        }
    }

    void disconnect() {
        HandlerList.unregisterAll(settingsListener);
        if (api != null) {
            try {
                invokeApi("unregister", new Class<?>[]{Plugin.class}, plugin);
            } catch (ReflectiveOperationException ex) {
                context.logger().warning("Could not unregister Aura dialog actions: " + rootMessage(ex));
            }
        }
        JavaResourcePackManager packs = plugin.getJavaResourcePackManager();
        if (packs != null) {
            packs.unregisterAdditionalPack("dialogengine");
            packs.unregisterAdditionalPack("dialogengine-player-icons");
        }
        if (packRefreshTask != null) packRefreshTask.cancel();
        packRefreshTask = null;
        if (pendingDialogTask != null) pendingDialogTask.cancel();
        pendingDialogTask = null;
        pendingDialogOpens.clear();
        selectedAdminCargo.clear();
        cachedDialogPack = null;
        drawnPack = null;
        api = null;
        engineLoader = null;
    }

    boolean isAvailable() {
        if (api == null) connect();
        return api != null;
    }

    String unavailableMessage() {
        if (connectionFailed) return "§cA integração interna do Dialog Engine falhou. Confira o log do servidor.";
        return "§cA integração do Dialog Engine ainda está inicializando. Tente novamente.";
    }

    boolean openWorlds(Player player) {
        return openWorlds(player, 0);
    }

    boolean openPlayerMain(Player player) {
        return openPlayerScreen(player, "main", 0);
    }

    boolean openBedrockPlayerMenu(Player player) {
        return openBedrockPlayerScreen(player, "main", 0);
    }

    boolean openBedrockWorldsMenu(Player player) {
        if (player == null || !player.isOnline()) return false;
        List<WorldInfo> worlds = worldRows();
        boolean pt = isPortuguese(player);
        boolean restarting = plugin.getMaintenanceManager() != null && plugin.getMaintenanceManager().isEnabled();
        int maxPlayers = maxPlayersPerWorld();
        List<ActionButton> buttons = new ArrayList<>();
        List<String> details = new ArrayList<>();
        for (WorldInfo world : worlds) {
            boolean blocked = !world.exists || (world.environment == World.Environment.NETHER && plugin.isNetherAccessBlocked())
                    || (world.environment == World.Environment.THE_END && plugin.isEndAccessBlocked());
            String state = restarting ? (pt ? "Reiniciando" : "Restarting")
                    : world.loaded ? "Online" : (pt ? "Offline" : "Offline");
            String row = world.name + " — " + environmentLabel(world.environment, pt) + " — " + state
                    + " — " + (pt ? "jogadores " : "players ") + world.players + " / " + maxPlayers;
            if (!world.exists) row += pt ? " — Indisponível" : " — Unavailable";
            else if (blocked) row += pt ? " — Bloqueado" : " — Blocked";
            details.add(row);
            if (blocked) continue;
            buttons.add(bedrockButton(world.name + " (" + world.players + "/" + maxPlayers + ")", null,
                    target -> {
                        if (teleport(target, world.id)) target.closeDialog();
                        else openBedrockWorldsMenu(target);
                    }));
        }
        String title = pt ? "Dimensões do servidor" : "Server dimensions";
        String body = (pt ? "Escolha uma dimensão para entrar:" : "Choose a dimension to join:")
                + "\n\n" + String.join("\n", details);
        showBedrockDialog(player, title, body, buttons, 1);
        return true;
    }

    private boolean openBedrockPlayerScreen(Player player, String screen, int page) {
        if (player == null || !player.isOnline()) return false;
        PlayerScreen data = buildPlayerScreen(player, screen, page);
        Map<String, String> values = data.values();
        boolean pt = isPortuguese(player);
        List<String> bodyLines = new ArrayList<>();
        String subtitle = values.getOrDefault("player_subtitle", "");
        if (!subtitle.isBlank()) bodyLines.add(subtitle);
        List<ActionButton> buttons = new ArrayList<>();
        for (int i = 0; i < data.actions().size(); i++) {
            String prefix = "player_" + (i + 1) + "_";
            String label = values.getOrDefault(prefix + "name", "").trim();
            if (label.isBlank()) continue;
            String detail = values.getOrDefault(prefix + "detail", "").trim();
            if (!detail.isBlank()) bodyLines.add(label + ": " + detail);
            String action = data.actions().get(i);
            if (action.equals("noop")) continue;
            buttons.add(bedrockButton(label, detail,
                    target -> handleBedrockPlayerAction(target, action, screen, page)));
        }

        if (screen.equals("product")) {
            addBodyValue(bodyLines, values, "player_product_description");
            addBodyValue(bodyLines, values, "player_buy_unit");
            addBodyValue(bodyLines, values, "player_sell_unit");
            addBodyValue(bodyLines, values, "player_buy_total");
            addBodyValue(bodyLines, values, "player_sell_total");
            addBodyValue(bodyLines, values, "player_balance");
            String quantity = player.getMetadata("aura_dialog_quantity").isEmpty() ? "1"
                    : player.getMetadata("aura_dialog_quantity").get(0).asString();
            for (String option : List.of("1", "16", "32", "64")) {
                String label = quantity.equals(option) ? (pt ? "Quantidade: " : "Quantity: ") + option
                        : (pt ? "Usar quantidade " : "Use quantity ") + option;
                buttons.add(bedrockButton(label, null, target -> {
                    target.setMetadata("aura_dialog_quantity",
                            new org.bukkit.metadata.FixedMetadataValue(plugin, option));
                    openBedrockPlayerScreen(target, "product", 0);
                }));
            }
            String buyAction = values.getOrDefault("player_buy_action", "noop");
            String sellAction = values.getOrDefault("player_sell_action", "noop");
            if (!buyAction.equals("noop")) {
                buttons.add(bedrockButton(values.getOrDefault("player_buy_button", pt ? "Comprar" : "Buy"),
                        null, target -> handleBedrockPlayerAction(target, buyAction, screen, page)));
            }
            if (!sellAction.equals("noop")) {
                buttons.add(bedrockButton(values.getOrDefault("player_sell_button", pt ? "Vender" : "Sell"),
                        null, target -> handleBedrockPlayerAction(target, sellAction, screen, page)));
            }
        }

        String pageLabel = values.getOrDefault("player_page", "");
        int[] pageRange = parsePageRange(pageLabel);
        if (pageRange[0] > 1) {
            int previousPage = pageRange[0] - 2;
            buttons.add(bedrockButton(pt ? "Página anterior" : "Previous page", null,
                    target -> openBedrockPlayerScreen(target, screen, previousPage)));
        }
        if (pageRange[0] < pageRange[1]) {
            int nextPage = pageRange[0];
            buttons.add(bedrockButton(pt ? "Próxima página" : "Next page", null,
                    target -> openBedrockPlayerScreen(target, screen, nextPage)));
        }
        if (!screen.equals("main")) {
            String parent = switch (screen) {
                case "shopcat" -> "shop";
                case "product" -> "shopcat";
                case "missioncat" -> "missions";
                default -> "main";
            };
            buttons.add(bedrockButton(pt ? "Voltar" : "Back", null,
                    target -> openBedrockPlayerScreen(target, parent, 0)));
        }
        showBedrockDialog(player, values.getOrDefault("player_title", pt ? "Menu" : "Menu"),
                String.join("\n\n", bodyLines), buttons, 1);
        return true;
    }

    private void handleBedrockPlayerAction(Player player, String raw, String currentScreen, int currentPage) {
        String[] parts = raw == null ? new String[0] : raw.trim().split("\\s+", 3);
        if (parts.length == 0) return;
        String action = parts[0].toLowerCase(Locale.ROOT);
        String value = parts.length > 1 ? parts[1] : "";
        switch (action) {
            case "shop", "homes", "warps", "missions", "rules" ->
                    openBedrockPlayerScreen(player, action, 0);
            case "tpa" -> {
                if (value.isBlank()) openBedrockPlayerScreen(player, "tpa", 0);
                else player.performCommand("tpa " + value);
            }
            case "shopcat" -> {
                player.setMetadata("aura_dialog_category", new org.bukkit.metadata.FixedMetadataValue(plugin, value));
                openBedrockPlayerScreen(player, "shopcat", 0);
            }
            case "product" -> {
                player.setMetadata("aura_dialog_product", new org.bukkit.metadata.FixedMetadataValue(plugin, value));
                player.setMetadata("aura_dialog_quantity", new org.bukkit.metadata.FixedMetadataValue(plugin, "1"));
                openBedrockPlayerScreen(player, "product", 0);
            }
            case "missioncat" -> {
                player.setMetadata("aura_dialog_mission_category", new org.bukkit.metadata.FixedMetadataValue(plugin, value));
                openBedrockPlayerScreen(player, "missioncat", 0);
            }
            case "page" -> {
                int requestedPage;
                try {
                    requestedPage = Integer.parseInt(parts.length > 2 ? parts[2] : "0");
                } catch (NumberFormatException ignored) {
                    requestedPage = currentPage;
                }
                openBedrockPlayerScreen(player, value, requestedPage);
            }
            case "home", "warp" -> player.performCommand(action + " " + value);
            case "mission" -> {
                String operation = parts.length > 2 ? parts[2] : "unavailable";
                if (plugin.getMissionManager() != null && operation.equals("activate")) {
                    if (!plugin.getMissionManager().activateMission(player, value)) {
                        player.sendMessage(plugin.tr("commands.missoes.activate_failed"));
                    }
                } else if (plugin.getMissionManager() != null && operation.equals("cancel")) {
                    if (!plugin.getMissionManager().cancelActiveMission(player)) {
                        player.sendMessage(plugin.tr("commands.cancelar.no_active_mission"));
                    }
                }
                openBedrockPlayerScreen(player, "missioncat", 0);
            }
            case "buy", "sell", "buy-selected", "sell-selected" -> {
                String itemId = action.endsWith("-selected")
                        ? player.getMetadata("aura_dialog_product").isEmpty() ? ""
                            : player.getMetadata("aura_dialog_product").get(0).asString()
                        : value;
                int amount = 1;
                if (action.endsWith("-selected") && !player.getMetadata("aura_dialog_quantity").isEmpty()) {
                    try {
                        amount = Math.max(1, Integer.parseInt(player.getMetadata("aura_dialog_quantity").get(0).asString()));
                    } catch (NumberFormatException ignored) {
                        amount = 1;
                    }
                } else if (parts.length > 2) {
                    try {
                        amount = Math.max(1, Integer.parseInt(parts[2]));
                    } catch (NumberFormatException ignored) {
                        amount = 1;
                    }
                }
                if (plugin.getShopManager() == null || !supportsShopItems()) {
                    player.sendMessage(org.bukkit.ChatColor.RED + (isPortuguese(player)
                            ? "A loja requer uma versão mais recente do AuraEssentials."
                            : "The shop requires a newer AuraEssentials version."));
                    return;
                }
                var item = plugin.getShopManager().getItemById(itemId);
                if (item == null) return;
                boolean buying = action.startsWith("buy");
                String error = buying ? plugin.getShopManager().buy(player, item, amount)
                        : plugin.getShopManager().sell(player, item, amount);
                if (error != null && !error.isBlank()) player.sendMessage(org.bukkit.ChatColor.RED + error);
                else player.sendMessage(org.bukkit.ChatColor.GREEN + (isPortuguese(player)
                        ? (buying ? "Compra concluída." : "Venda concluída.")
                        : (buying ? "Purchase complete." : "Sale complete.")));
                openBedrockPlayerScreen(player, currentScreen, currentPage);
            }
            case "noop" -> { }
            default -> { }
        }
    }

    private void showBedrockDialog(Player player, String title, String body,
                                   List<ActionButton> buttons, int columns) {
        ActionButton close = bedrockButton(isPortuguese(player) ? "Fechar" : "Close", null, ignored -> { });
        Dialog dialog = Dialog.create(factory -> factory.empty()
                .base(DialogBase.builder(Component.text(plainBedrockText(title)))
                        .externalTitle(Component.text(plainBedrockText(title)))
                        .canCloseWithEscape(true)
                        .pause(false)
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .body(List.of(DialogBody.plainMessage(Component.text(plainBedrockText(body)), 300)))
                        .build())
                .type(DialogType.multiAction(buttons, close, columns)));
        player.showDialog(dialog);
    }

    private ActionButton bedrockButton(String label, String tooltip, java.util.function.Consumer<Player> action) {
        ActionButton.Builder builder = ActionButton.builder(Component.text(plainBedrockText(label))).width(220);
        if (tooltip != null && !tooltip.isBlank()) builder.tooltip(Component.text(plainBedrockText(tooltip)));
        return builder.action(DialogAction.customClick((view, audience) -> {
            if (audience instanceof Player target && target.isOnline()) {
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (target.isOnline()) action.accept(target);
                });
            }
        }, ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(2)).build())).build();
    }

    private static String plainBedrockText(String value) {
        String stripped = org.bukkit.ChatColor.stripColor(value == null ? "" : value);
        return stripped.codePoints()
                .filter(codePoint -> !(codePoint >= 0xE000 && codePoint <= 0xF8FF)
                        && !(codePoint >= 0xF0000 && codePoint <= 0xFFFFD)
                        && !(codePoint >= 0x100000 && codePoint <= 0x10FFFD))
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
                .toString();
    }

    private static void addBodyValue(List<String> lines, Map<String, String> values, String key) {
        String value = values.getOrDefault(key, "").trim();
        if (!value.isBlank()) lines.add(value);
    }

    private static int[] parsePageRange(String label) {
        int separator = label.lastIndexOf('/');
        if (separator < 0) return new int[]{1, 1};
        try {
            int current = Integer.parseInt(label.substring(0, separator).replaceAll("\\D+", ""));
            int total = Integer.parseInt(label.substring(separator + 1).replaceAll("\\D+", ""));
            return new int[]{Math.max(1, current), Math.max(1, total)};
        } catch (NumberFormatException ignored) {
            return new int[]{1, 1};
        }
    }

    private boolean openPlayerScreen(Player player, String screen, int page) {
        if (player == null || !player.isOnline()) return false;
        PlayerScreen data = buildPlayerScreen(player, screen, page);
        return open(player, playerDialogId(screen), data.values);
    }

    private record PlayerScreen(Map<String, String> values, List<String> actions) {}

    private PlayerScreen buildPlayerScreen(Player player, String screen, int page) {
        boolean pt = isPortuguese(player);
        if ((screen.equals("missions") || screen.equals("missioncat")) && !supportsMissionApi()) {
            return unavailableMissionScreen(player, screen, pt);
        }
        List<String[]> rows = new ArrayList<>();
        String title = pt ? "Menu dos Jogadores" : "Player Menu";
        String subtitle = player.getName();
        String kind = screen;
        switch (screen) {
            case "main" -> {
                title = pt ? "Menu dos Jogadores" : "Player Menu";
                String rank = plugin.getCargoManager() == null ? (pt ? "Membro" : "Member")
                        : plugin.getCargoManager().getDisplayLabel(player.getUniqueId());
                subtitle = "Rank: " + rank;
                rows.add(row(pt ? "Loja" : "Shop", "", moduleEnabled("loja") ? "shop" : "noop"));
                rows.add(row("Homes", "", moduleEnabled("sethome") ? "homes" : "noop"));
                rows.add(row("Warps", "", moduleEnabled("warp") ? "warps" : "noop"));
                rows.add(row(pt ? "Missões" : "Missions", "",
                        moduleEnabled("missao") && supportsMissionApi() ? "missions" : "noop"));
                rows.add(row(pt ? "Regras" : "Rules", "", moduleEnabled("regras") ? "rules" : "noop"));
                rows.add(row("TPA", "", moduleEnabled("tpa") ? "tpa" : "noop"));
            }
            case "shop" -> {
                title = pt ? "Loja" : "Shop"; subtitle = pt ? "Categorias" : "Categories";
                for (com.rogih.kingdoms.shop.ShopCategory category : com.rogih.kingdoms.shop.ShopCategory.values()) {
                    if (category == com.rogih.kingdoms.shop.ShopCategory.LOJA_VIP
                            && (plugin.getExclusiveShopManager() == null || !plugin.getExclusiveShopManager().isExclusiveShopEnabled())) continue;
                    rows.add(row(category.getDisplayName(), category == com.rogih.kingdoms.shop.ShopCategory.LOJA_VIP
                                    ? credits(player, pt) : (pt ? "Ver produtos" : "View products"), "shopcat " + category.name()));
                }
            }
            case "shopcat" -> {
                com.rogih.kingdoms.shop.ShopCategory category = safeCategory(player.getMetadata("aura_dialog_category").isEmpty()
                        ? "" : player.getMetadata("aura_dialog_category").get(0).asString());
                if (category == null) category = com.rogih.kingdoms.shop.ShopCategory.COMIDA;
                title = category.getDisplayName();
                boolean exclusive = category == com.rogih.kingdoms.shop.ShopCategory.LOJA_VIP;
                subtitle = exclusive ? credits(player, pt) : (pt ? "Produtos disponíveis" : "Available products");
                if (plugin.getShopManager() != null && supportsShopItems()) {
                    List<com.rogih.kingdoms.shop.ShopItem> items = plugin.getShopManager().getItemsByCategory(category, player);
                    for (int i = 0; i < items.size(); i++) {
                        var item = items.get(i);
                        String price = (exclusive ? "¢ " : "$") + moneyText(exclusive
                                ? item.getBuyPrice() : item.getBuyPrice());
                        rows.add(row(productName(item), clipText(price + " · " + item.getMaterial().name().toLowerCase(Locale.ROOT), 38), "product " + item.getId()));
                    }
                } else {
                    title = pt ? "Loja indisponível" : "Shop unavailable";
                    subtitle = pt ? "Atualize o AuraEssentials para usar esta tela." : "Update AuraEssentials to use this screen.";
                }
                kind = "shopcat";
            }
            case "product" -> {
                String itemId = player.getMetadata("aura_dialog_product").isEmpty() ? ""
                        : player.getMetadata("aura_dialog_product").get(0).asString();
                var item = plugin.getShopManager() == null || !supportsShopItems() ? null : plugin.getShopManager().getItemById(itemId);
                if (item == null) {
                    title = pt ? "Produto indisponível" : "Product unavailable";
                    subtitle = "";
                } else {
                    title = (pt ? "Loja · " : "Shop · ") + item.getCategory().getDisplayName();
                    boolean exclusive = item.getCategory() == com.rogih.kingdoms.shop.ShopCategory.LOJA_VIP;
                    String currency = exclusive ? (pt ? "créditos" : "credits") : (pt ? "moedas" : "coins");
                    subtitle = (pt ? "Compra: " : "Buy: ") + moneyText(item.getBuyPrice()) + " " + currency
                            + " · " + (pt ? "Venda: " : "Sell: ") + moneyText(item.getSellPrice()) + " " + currency;
                    if (exclusive) subtitle += " · " + credits(player, pt);
                    rows.add(row(pt ? "Comprar 1" : "Buy 1", title, "buy " + itemId));
                    rows.add(row(pt ? "Vender 1" : "Sell 1", title, "sell " + itemId));
                }
            }
            case "homes" -> {
                title = "Homes";
                List<String> names = plugin.getHomeManager() == null ? List.of() : plugin.getHomeManager().getHomeNames(player.getUniqueId());
                int limit = plugin.getHomeManager() == null ? 0 : plugin.getHomeManager().getHomeLimit(player.getUniqueId());
                subtitle = names.size() + " / " + (limit < 0 ? "∞" : limit);
                for (int i = Math.max(0, page) * 4; i < Math.min(names.size(), Math.max(0, page) * 4 + 4); i++) {
                    String name = names.get(i);
                    var location = plugin.getHomeManager().getHome(player.getUniqueId(), name);
                    String detail = location == null ? (pt ? "Mundo indisponível" : "World unavailable")
                            : location.getWorld().getName() + " · " + location.getBlockX() + ", " + location.getBlockY() + ", " + location.getBlockZ();
                    rows.add(row(clipText(name, 30), clipText(detail, 44), "home " + name));
                }
            }
            case "warps" -> {
                title = pt ? "Warps" : "Warps";
                List<String> names = plugin.getWarpManager() == null ? List.of() : plugin.getWarpManager().getWarpNames();
                subtitle = pt ? "Locais disponíveis" : "Available locations";
                names.sort(String.CASE_INSENSITIVE_ORDER);
                for (int i = Math.max(0, page) * 4; i < Math.min(names.size(), Math.max(0, page) * 4 + 4); i++) {
                    var warp = plugin.getWarpManager().getWarp(names.get(i));
                    if (warp != null) rows.add(row(clipText(warp.name, 30), clipText(warp.worldName + " · " + (int) warp.x + ", " + (int) warp.y + ", " + (int) warp.z, 44), "warp " + warp.name));
                }
            }
            case "missions" -> {
                title = pt ? "Missões" : "Missions"; subtitle = pt ? "Categorias" : "Categories";
                for (com.rogih.kingdoms.missions.MissionCategory category : com.rogih.kingdoms.missions.MissionCategory.values()) {
                    rows.add(row(category.getDisplayName(), pt ? "Ver objetivos" : "View objectives", "missioncat " + category.name()));
                }
            }
            case "missioncat" -> {
                String id = player.getMetadata("aura_dialog_mission_category").isEmpty() ? "MOBS"
                        : player.getMetadata("aura_dialog_mission_category").get(0).asString();
                com.rogih.kingdoms.missions.MissionCategory category;
                try { category = com.rogih.kingdoms.missions.MissionCategory.valueOf(id); }
                catch (Exception ignored) { category = com.rogih.kingdoms.missions.MissionCategory.MOBS; }
                title = category.getDisplayName();
                String active = plugin.getMissionManager() == null ? null : plugin.getMissionManager().getActiveMissionId(player.getUniqueId());
                subtitle = active == null ? (pt ? "Escolha uma missão" : "Choose a mission") : (pt ? "Ativa: " : "Active: ") + active;
                List<com.rogih.kingdoms.missions.MissionDefinition> missions = plugin.getMissionManager() == null ? List.of()
                        : plugin.getMissionManager().getMissionsByCategory(category);
                for (int i = 0; i < missions.size(); i++) {
                    var mission = missions.get(i);
                    boolean isActive = plugin.getMissionManager().isMissionActive(player.getUniqueId(), mission.getId());
                    String activeId = plugin.getMissionManager().getActiveMissionId(player.getUniqueId());
                    boolean anotherActive = activeId != null && !activeId.equalsIgnoreCase(mission.getId());
                    long cooldown = plugin.getMissionManager().getCooldownRemainingSeconds(player.getUniqueId(), mission);
                    int progress = plugin.getMissionManager().getProgress(player.getUniqueId(), mission);
                    String description = mission.getDescription().isEmpty() ? ""
                            : org.bukkit.ChatColor.stripColor(org.bukkit.ChatColor.translateAlternateColorCodes('&', mission.getDescription().get(0)));
                    long remaining = isActive ? plugin.getMissionManager().getRemainingSeconds(player.getUniqueId(), mission) : cooldown;
                    String state = isActive ? (pt ? " · Ativa " : " · Active ") + durationShort(remaining)
                            : anotherActive ? (pt ? " · Outra missão ativa" : " · Another mission active")
                            : cooldown > 0 ? (pt ? " · Recarga " : " · Cooldown ") + durationShort(remaining) : "";
                    long minutes = Math.max(1L, (mission.getTimeLimitSeconds() + 59L) / 60L);
                    String reward = moneyText(mission.getRewardMoney());
                    String detail = clipText((description.isBlank() ? "" : description + " · ")
                            + progress + "/" + mission.getTargetAmount() + " · $" + reward + " · " + minutes + "m" + state, 72);
                    String missionAction = isActive ? "mission " + mission.getId() + " cancel"
                            : (anotherActive || cooldown > 0) ? "mission " + mission.getId() + " unavailable"
                            : "mission " + mission.getId() + " activate";
                    rows.add(row(clipText(mission.getDisplayName(), 24), detail, missionAction));
                }
            }
            case "rules" -> {
                title = pt ? "Regras" : "Rules";
                List<String> rules = plugin.getConfig().getStringList("texts.regras");
                subtitle = (pt ? "Página " : "Page ") + (page + 1) + " / " + Math.max(1, (rules.size() + 3) / 4);
                for (int i = Math.max(0, page) * 4; i < Math.min(rules.size(), Math.max(0, page) * 4 + 4); i++)
                    rows.add(row((pt ? "Regra " : "Rule ") + (i + 1),
                            clipText(org.bukkit.ChatColor.stripColor(org.bukkit.ChatColor.translateAlternateColorCodes('&', rules.get(i))), 82), "noop"));
            }
            case "tpa" -> {
                title = "TPA"; subtitle = pt ? "Jogadores online" : "Online players";
                for (Player target : Bukkit.getOnlinePlayers()) if (!target.equals(player))
                    rows.add(row(target.getName(), pt ? "Enviar pedido" : "Send request", "tpa " + target.getName()));
            }
            default -> { }
        }
        int pageCount = switch (kind) {
            case "main" -> 1;
            case "shop", "missions" -> 1;
            case "tpa" -> Math.max(1, (rows.size() + 3) / 4);
            case "homes" -> Math.max(1, (plugin.getHomeManager() == null ? 0 : plugin.getHomeManager().getHomeNames(player.getUniqueId()).size() + 3) / 4);
            case "warps" -> Math.max(1, (plugin.getWarpManager() == null ? 0 : plugin.getWarpManager().getWarpNames().size() + 3) / 4);
            case "rules" -> Math.max(1, (plugin.getConfig().getStringList("texts.regras").size() + 3) / 4);
            case "shopcat" -> {
                var category = safeCategory(player.getMetadata("aura_dialog_category").isEmpty() ? "" : player.getMetadata("aura_dialog_category").get(0).asString());
                int size = category == null || plugin.getShopManager() == null || !supportsShopItems() ? 0
                        : plugin.getShopManager().getItemsByCategory(category, player).size();
                yield Math.max(1, (size + 3) / 4);
            }
            case "missioncat" -> {
                com.rogih.kingdoms.missions.MissionCategory category;
                try { category = com.rogih.kingdoms.missions.MissionCategory.valueOf(player.getMetadata("aura_dialog_mission_category").isEmpty()
                        ? "MOBS" : player.getMetadata("aura_dialog_mission_category").get(0).asString()); }
                catch (Exception ignored) { category = com.rogih.kingdoms.missions.MissionCategory.MOBS; }
                int size = plugin.getMissionManager() == null ? 0 : plugin.getMissionManager().getMissionsByCategory(category).size();
                yield Math.max(1, (size + 3) / 4);
            }
            default -> 1;
        };
        int safePage = Math.min(Math.max(0, page), pageCount - 1);
        String pageLabel = (safePage + 1) + "/" + pageCount;
        if (screen.equals("shop")) title = (pt ? "Loja" : "Shop") + " · " + pageLabel;
        else if (screen.equals("shopcat")) {
            com.rogih.kingdoms.shop.ShopCategory category = safeCategory(player.getMetadata("aura_dialog_category").isEmpty()
                    ? "" : player.getMetadata("aura_dialog_category").get(0).asString());
            title = (pt ? "Loja" : "Shop") + " · " + (category == null ? "" : category.getDisplayName()) + " · " + pageLabel;
            if (category == com.rogih.kingdoms.shop.ShopCategory.LOJA_VIP) title += " · " + credits(player, pt);
        } else if (screen.equals("homes")) {
            int limit = plugin.getHomeManager() == null ? 0 : plugin.getHomeManager().getHomeLimit(player.getUniqueId());
            int count = plugin.getHomeManager() == null ? 0 : plugin.getHomeManager().getHomeNames(player.getUniqueId()).size();
            title = (pt ? "Homes " : "Homes ") + count + "/" + (limit < 0 ? "∞" : limit) + " · " + pageLabel;
        } else if (screen.equals("warps")) title = (pt ? "Warps" : "Warps") + " · " + pageLabel;
        else if (screen.equals("rules")) title = (pt ? "Regras" : "Rules") + " · " + pageLabel;
        else if (screen.equals("tpa")) title = "TPA · " + pageLabel;
        else if (screen.equals("missioncat")) {
            String category = plugin.getMissionManager() == null ? "" : player.getMetadata("aura_dialog_mission_category").isEmpty()
                    ? "MOBS" : player.getMetadata("aura_dialog_mission_category").get(0).asString();
            String categoryLabel = category;
            try { categoryLabel = com.rogih.kingdoms.missions.MissionCategory.valueOf(category).getDisplayName(); }
            catch (Exception ignored) { }
            title = (pt ? "Missões" : "Missions") + " · " + categoryLabel + " · " + pageLabel;
        }
        Map<String, String> values = new LinkedHashMap<>();
        put(values, "player_title", title);
        put(values, "player_screen", kind);
        put(values, "player_category", player.getMetadata("aura_dialog_category").isEmpty() ? "COMIDA"
                : player.getMetadata("aura_dialog_category").get(0).asString());
        put(values, "player_mission_category", player.getMetadata("aura_dialog_mission_category").isEmpty() ? "MOBS"
                : player.getMetadata("aura_dialog_mission_category").get(0).asString());
        put(values, "player_subtitle", subtitle);
        put(values, "player_name", player.getName());
        put(values, "player_welcome", (pt ? "Bem-vindo, " : "Welcome, ") + player.getName());
        put(values, "player_rank", subtitle);
        put(values, "player_page", (pt ? "Página " : "Page ") + (safePage + 1) + " / " + pageCount);
        put(values, "player_back", pt ? "Voltar" : "Back");
        put(values, "player_back_footer", screen.equals("main") ? (pt ? "Fechar" : "Close")
                : (pt ? "Voltar" : "Back"));
        put(values, "player_prev", pt ? "Anterior" : "Previous");
        put(values, "player_next", pt ? "Próxima" : "Next");
        put(values, "player_close", pt ? "Fechar" : "Close");
        put(values, "player_credit_store", pt ? "Loja de Créditos" : "Credit Store");
        put(values, "player_wiki_button", pt ? "Abrir wiki oficial" : "Open official wiki");
        put(values, "player_wiki_url", plugin.getConfig().getString("texts.regrasWikiUrl", "https://rochaprojects.github.io/guerradereinos/"));
        put(values, "player_prev_action", "page " + kind + " " + Math.max(0, safePage - 1));
        put(values, "player_next_action", "page " + kind + " " + Math.min(pageCount - 1, safePage + 1));
        put(values, "player_back_action", screen.equals("main") ? "close" : "back " + screen);
        List<String> configuredRules = plugin.getConfig().getStringList("texts.regras");
        for (int i = 0; i < 4; i++) {
            String rule = i < configuredRules.size() ? org.bukkit.ChatColor.stripColor(
                    org.bukkit.ChatColor.translateAlternateColorCodes('&', configuredRules.get(i))) : "";
            put(values, "rule_" + (i + 1) + "_title", rule.isBlank() ? "" : (pt ? "Regra " : "Rule ") + (safePage * 4 + i + 1));
            put(values, "rule_" + (i + 1) + "_text", rule);
        }
        int quantity = 1;
        try {
            if (!player.getMetadata("aura_dialog_quantity").isEmpty()) {
                quantity = Math.max(1, Integer.parseInt(player.getMetadata("aura_dialog_quantity").get(0).asString()));
            }
        } catch (NumberFormatException ignored) { }
        put(values, "player_quantity_label", (pt ? "Quantidade · selecionada: " : "Quantity · selected: ") + quantity + "x");
        for (int option : new int[]{1, 16, 32, 64}) {
            put(values, "player_quantity_" + option, option + "x");
            put(values, "player_quantity_" + option + "_icon", quantity == option ? "ui:check" : "item:air");
        }
        var selectedProduct = screen.equals("product") && plugin.getShopManager() != null && supportsShopItems()
                ? plugin.getShopManager().getItemById(player.getMetadata("aura_dialog_product").isEmpty() ? ""
                    : player.getMetadata("aura_dialog_product").get(0).asString()) : null;
        boolean selectedExclusive = selectedProduct != null
                && selectedProduct.getCategory() == com.rogih.kingdoms.shop.ShopCategory.LOJA_VIP;
        com.rogih.kingdoms.shop.ShopCategory activeCategory = screen.equals("shopcat")
                ? safeCategory(player.getMetadata("aura_dialog_category").isEmpty() ? ""
                    : player.getMetadata("aura_dialog_category").get(0).asString()) : null;
        boolean creditBalance = selectedExclusive || activeCategory == com.rogih.kingdoms.shop.ShopCategory.LOJA_VIP;
        double balance = creditBalance
                ? (plugin.getCreditManager() == null ? 0 : plugin.getCreditManager().getBalance(player.getUniqueId()))
                : (plugin.getEconomyManager() == null ? 0 : plugin.getEconomyManager().getBalance(player.getUniqueId()));
        String currency = creditBalance ? (pt ? "créditos" : "credits") : (pt ? "moedas" : "coins");
        put(values, "player_balance", clipText((pt ? "Saldo: " : "Balance: ") + moneyText(balance)
                + (creditBalance ? " cr" : ""), 24));
        put(values, "player_product_name", "");
        put(values, "player_product_description", "");
        put(values, "player_product_icon", "item:paper");
        put(values, "player_product_material", "paper");
        put(values, "player_buy_unit", "");
        put(values, "player_sell_unit", "");
        put(values, "player_buy_total", "");
        put(values, "player_sell_total", "");
        put(values, "player_buy_button", pt ? "Comprar" : "Buy");
        put(values, "player_sell_button", pt ? "Vender" : "Sell");
        put(values, "player_buy_action", selectedProduct == null ? "noop" : "buy-selected");
        put(values, "player_sell_action", selectedProduct == null || selectedExclusive || selectedProduct.getSellPrice() <= 0
                ? "noop" : "sell-selected");
        if (selectedProduct != null) {
            put(values, "player_product_name", productName(selectedProduct));
            put(values, "player_product_description", clipText(selectedProduct.getCustomLore().isEmpty()
                    ? (pt ? "Produto da loja" : "Shop product")
                    : org.bukkit.ChatColor.stripColor(org.bukkit.ChatColor.translateAlternateColorCodes('&', selectedProduct.getCustomLore().get(0))), 72));
            put(values, "player_product_icon", productIcon(selectedProduct));
            put(values, "player_product_material", iconMaterialKey(selectedProduct));
            put(values, "player_buy_unit", (pt ? "Compra: " : "Buy: ") + moneyText(selectedProduct.getBuyPrice()) + " " + currency + (pt ? " / unidade" : " / unit"));
            put(values, "player_sell_unit", (pt ? "Venda: " : "Sell: ") + moneyText(selectedProduct.getSellPrice()) + " " + currency + (pt ? " / unidade" : " / unit"));
            put(values, "player_buy_total", (pt ? "Total da compra: " : "Purchase total: ") + moneyText(selectedProduct.getBuyPrice() * quantity) + " " + currency);
            put(values, "player_sell_total", (pt ? "Total da venda: " : "Sale total: ") + moneyText(selectedProduct.getSellPrice() * quantity) + " " + currency);
            if (selectedExclusive || selectedProduct.getSellPrice() <= 0) {
                put(values, "player_sell_button", pt ? "Indisponível" : "Unavailable");
            }
        }
        List<String> actions = new ArrayList<>();
        int slots = screen.equals("main") ? 6 : screen.equals("shop") ? 8 : screen.equals("missions") ? 3 : screen.equals("product") ? 0 : 4;
        int sliceStart = switch (screen) {
            case "main", "missions" -> 0;
            case "missioncat", "tpa", "shopcat" -> safePage * 4;
            case "shop" -> safePage * 8;
            default -> 0;
        };
        if (screen.equals("main")) sliceStart = 0;
        for (int i = 0; i < slots; i++) {
            String prefix = "player_" + (i + 1) + "_";
            int rowIndex = sliceStart + i;
            String[] row = rowIndex < rows.size() ? rows.get(rowIndex) : new String[]{"", "", "noop"};
            put(values, prefix + "name", clipText(row[0], 26));
            put(values, prefix + "detail", clipText(row[1], 38));
            put(values, prefix + "action", row[2]);
            put(values, prefix + "material", "paper");
            put(values, prefix + "status", "");
            put(values, prefix + "buy_button", pt ? "Comprar" : "Buy");
            put(values, prefix + "sell_button", pt ? "Vender" : "Sell");
            String productActionId = row[2].startsWith("product ") ? row[2].substring(8) : "";
            // Both list actions open the same detail screen; buying/selling happens there.
            put(values, prefix + "buy_action", productActionId.isBlank() ? "noop" : "product " + productActionId);
            put(values, prefix + "sell_action", productActionId.isBlank() ? "noop" : "product " + productActionId);
            String icon = "item:paper";
            if (screen.equals("homes")) icon = "item:snowball";
            else if (screen.equals("warps")) icon = "item:ender_pearl";
            else if (screen.equals("missions")) {
                icon = switch (row[2]) {
                    case "missioncat MOBS" -> "head:MHF_Zombie";
                    case "missioncat MINERACAO" -> "item:iron_pickaxe";
                    case "missioncat PLANTACAO" -> "item:wheat";
                    default -> "item:paper";
                };
            }
            else if (screen.equals("rules")) icon = "item:red_candle";
            else if (screen.equals("shop") && row[2].startsWith("shopcat ")) {
                icon = switch (row[2].substring(8)) {
                    case "BLOCOS" -> "img:dkdnz5pi8";
                    case "MINERIOS" -> "item:diamond";
                    case "DROPS_MOBS" -> "item:blaze_rod";
                    case "COMIDA" -> "item:cooked_beef";
                    case "PLANTACAO" -> "item:carrot";
                    case "LIVROS_ENCANTADOS" -> "item:enchanted_book";
                    case "MADEIRAS" -> "item:oak_log";
                    case "LOJA_VIP" -> "item:nether_star";
                    default -> "item:paper";
                };
            }
            else if ((screen.equals("shopcat") && row[2].startsWith("product ") || screen.equals("product"))
                    && plugin.getShopManager() != null && supportsShopItems()) {
                String id = screen.equals("product") && !player.getMetadata("aura_dialog_product").isEmpty()
                        ? player.getMetadata("aura_dialog_product").get(0).asString()
                        : row[2].startsWith("product ") ? row[2].substring(8) : "";
                var product = plugin.getShopManager().getItemById(id);
                if (product != null) {
                    icon = productIcon(product);
                    put(values, prefix + "material", iconMaterialKey(product));
                }
            } else if (screen.equals("missioncat") && plugin.getMissionManager() != null && row[2].startsWith("mission ")) {
                String missionId = row[2].split("\\s+", 3)[1];
                com.rogih.kingdoms.missions.MissionCategory category;
                try { category = com.rogih.kingdoms.missions.MissionCategory.valueOf(player.getMetadata("aura_dialog_mission_category").isEmpty()
                        ? "MOBS" : player.getMetadata("aura_dialog_mission_category").get(0).asString()); }
                catch (Exception ignored) { category = com.rogih.kingdoms.missions.MissionCategory.MOBS; }
                for (var definition : plugin.getMissionManager().getMissionsByCategory(category)) {
                    if (definition.getId().equalsIgnoreCase(missionId)) { icon = missionIcon(definition); break; }
                }
            }
            if (!screen.equals("main")) put(values, prefix + "icon", icon);
            String button = "";
            if (!row[0].isBlank()) button = switch (screen) {
                case "main" -> row[2].equals("noop") ? (pt ? "Indisponível" : "Unavailable") : (pt ? "Abrir" : "Open");
                case "shop" -> pt ? "Abrir" : "Open";
                case "missions" -> pt ? "Ver missões" : "View missions";
                case "shopcat" -> pt ? "Ver" : "View";
                case "product" -> row[2].startsWith("buy ") ? (pt ? "Comprar" : "Buy") : (pt ? "Vender" : "Sell");
                case "homes" -> pt ? "Ir" : "Go";
                case "warps" -> pt ? "Teleportar" : "Teleport";
                case "rules" -> "";
                case "missioncat" -> row[2].endsWith(" activate") ? (pt ? "Ativar" : "Activate")
                        : row[2].endsWith(" cancel") ? (pt ? "Desativar" : "Deactivate")
                        : (pt ? "Indisponível" : "Unavailable");
                case "tpa" -> pt ? "Pedir TPA" : "Request TPA";
                default -> pt ? "Abrir" : "Open";
            };
            put(values, prefix + "button", button);
            if (screen.equals("shopcat") && !productActionId.isBlank()) {
                put(values, prefix + "buy_button", pt ? "Comprar" : "Buy");
                // Buy opens the reviewed product detail; the actual purchase uses
                // its quantity selector and then calls ShopManager.
                put(values, prefix + "buy_action", "product " + productActionId);
                var cardProduct = plugin.getShopManager() == null ? null : plugin.getShopManager().getItemById(productActionId);
                boolean canSell = cardProduct != null && cardProduct.getCategory() != com.rogih.kingdoms.shop.ShopCategory.LOJA_VIP
                        && cardProduct.getSellPrice() > 0;
                put(values, prefix + "sell_button", canSell ? (pt ? "Vender" : "Sell") : (pt ? "Indisponível" : "Unavailable"));
                put(values, prefix + "sell_action", canSell ? "product " + productActionId : "noop");
            }
            if (screen.equals("missioncat")) {
                String missionId = row[2].startsWith("mission ") ? row[2].split("\\s+", 3)[1] : "";
                com.rogih.kingdoms.missions.MissionDefinition mission = null;
                if (!missionId.isBlank() && plugin.getMissionManager() != null) {
                    com.rogih.kingdoms.missions.MissionCategory category;
                    try { category = com.rogih.kingdoms.missions.MissionCategory.valueOf(player.getMetadata("aura_dialog_mission_category").isEmpty()
                            ? "MOBS" : player.getMetadata("aura_dialog_mission_category").get(0).asString()); }
                    catch (Exception ignored) { category = com.rogih.kingdoms.missions.MissionCategory.MOBS; }
                    for (var definition : plugin.getMissionManager().getMissionsByCategory(category)) {
                        if (definition.getId().equalsIgnoreCase(missionId)) { mission = definition; break; }
                    }
                }
                if (mission != null) {
                    String objective = mission.getDescription().isEmpty() ? "" : org.bukkit.ChatColor.stripColor(
                            org.bukkit.ChatColor.translateAlternateColorCodes('&', mission.getDescription().get(0)));
                    int progress = plugin.getMissionManager().getProgress(player.getUniqueId(), mission);
                    long remaining = plugin.getMissionManager().isMissionActive(player.getUniqueId(), mission.getId())
                            ? plugin.getMissionManager().getRemainingSeconds(player.getUniqueId(), mission)
                            : plugin.getMissionManager().getCooldownRemainingSeconds(player.getUniqueId(), mission);
                    String state = plugin.getMissionManager().isMissionActive(player.getUniqueId(), mission.getId())
                            ? (pt ? "Ativa · " : "Active · ") + durationShort(remaining)
                            : remaining > 0 ? (pt ? "Recarga · " : "Cooldown · ") + durationShort(remaining)
                            : (pt ? "Disponível" : "Available");
                    put(values, prefix + "objective", objective);
                    put(values, prefix + "status", progress + "/" + mission.getTargetAmount() + " · "
                            + moneyText(mission.getRewardMoney()) + " " + (pt ? "moedas" : "coins") + " · "
                            + durationShort(mission.getTimeLimitSeconds()) + " · " + state);
                } else {
                    put(values, prefix + "objective", "");
                    put(values, prefix + "status", row[1]);
                }
            }
            actions.add(row[2]);
        }
        put(values, "player_page_action", "page " + kind + " " + safePage);
        return new PlayerScreen(values, actions);
    }

    private static String[] row(String title, String detail, String action) { return new String[]{title, detail, action}; }
    private PlayerScreen unavailableMissionScreen(Player player, String screen, boolean pt) {
        Map<String, String> values = new LinkedHashMap<>();
        put(values, "player_title", pt ? "Missões indisponíveis" : "Missions unavailable");
        put(values, "player_screen", screen);
        put(values, "player_mission_category", player.getMetadata("aura_dialog_mission_category").isEmpty() ? "MOBS"
                : player.getMetadata("aura_dialog_mission_category").get(0).asString());
        put(values, "player_subtitle", pt ? "Atualize o AuraEssentials para habilitar as missões neste menu."
                : "Update AuraEssentials to enable missions in this menu.");
        put(values, "player_page", "1 / 1");
        put(values, "player_page_action", "page " + screen + " 0");
        put(values, "player_back_footer", pt ? "Voltar" : "Back");
        put(values, "player_back_action", "back");
        put(values, "player_close", pt ? "Fechar" : "Close");
        put(values, "player_prev", pt ? "Anterior" : "Previous");
        put(values, "player_prev_action", "noop");
        put(values, "player_next", "");
        put(values, "player_next_action", "noop");
        for (int i = 1; i <= 4; i++) {
            String prefix = "player_" + i + "_";
            put(values, prefix + "name", "");
            put(values, prefix + "detail", "");
            put(values, prefix + "objective", "");
            put(values, prefix + "status", "");
            put(values, prefix + "icon", "ui:warning");
            put(values, prefix + "button", "");
            put(values, prefix + "action", "noop");
        }
        put(values, "player_1_name", pt ? "Atualize o AuraEssentials" : "Update AuraEssentials");
        put(values, "player_1_detail", pt ? "A API de missões não está disponível nesta versão."
                : "The missions API is unavailable in this version.");
        put(values, "player_1_objective", pt ? "A API de missões não está disponível nesta versão."
                : "The missions API is unavailable in this version.");
        return new PlayerScreen(values, List.of());
    }

    private static String productIcon(com.rogih.kingdoms.shop.ShopItem product) {
        return "item:" + iconMaterialKey(product);
    }

    private static String iconMaterialKey(com.rogih.kingdoms.shop.ShopItem product) {
        if (product.getCategory() == com.rogih.kingdoms.shop.ShopCategory.LIVROS_ENCANTADOS) {
            return "enchanted_book";
        }
        org.bukkit.Material material = product.getIconMaterial() != null && product.getIconMaterial() != org.bukkit.Material.AIR
                ? product.getIconMaterial() : product.getMaterial();
        return material == null || material == org.bukkit.Material.AIR
                ? "paper" : material.getKey().getKey().toLowerCase(Locale.ROOT);
    }

    private static String productName(com.rogih.kingdoms.shop.ShopItem product) {
        String name = product.getDisplayName() == null ? "" : product.getDisplayName().trim();
        if (product.getCategory() == com.rogih.kingdoms.shop.ShopCategory.LIVROS_ENCANTADOS) {
            name = name.replaceFirst("(?i)^livro\\s+", "").replaceFirst("(?i)^book\\s+", "");
        }
        return clipText(name, 30);
    }

    private static String clipText(String text, int maxCodePoints) {
        if (text == null) return "";
        String clean = text.replaceAll("\\s+", " ").trim();
        int count = clean.codePointCount(0, clean.length());
        if (count <= maxCodePoints) return clean;
        int end = clean.offsetByCodePoints(0, Math.max(0, maxCodePoints - 1));
        return clean.substring(0, end).stripTrailing() + "…";
    }

    private static String missionIcon(com.rogih.kingdoms.missions.MissionDefinition mission) {
        if (mission.getCategory() == com.rogih.kingdoms.missions.MissionCategory.MOBS) {
            String key = mission.getTargetKey().toLowerCase(Locale.ROOT);
            if (key.contains("skeleton")) return "head:MHF_Skeleton";
            if (key.contains("creeper")) return "head:MHF_Creeper";
            if (key.contains("piglin")) return "head:MHF_PigZombie";
            if (key.contains("spider")) return "head:MHF_Spider";
            if (key.contains("zombie")) return "head:MHF_Zombie";
            return "head:MHF_Zombie";
        }
        org.bukkit.Material material = org.bukkit.Material.matchMaterial(mission.getTargetKey());
        if (material == null) material = org.bukkit.Material.matchMaterial(mission.getTargetKey().toUpperCase(Locale.ROOT));
        return material == null ? "ui:warning" : "item:" + material.name().toLowerCase(Locale.ROOT);
    }
    private boolean moduleEnabled(String key) {
        return plugin.getModuleToggleManager() == null || plugin.getModuleToggleManager().isEnabled(key);
    }
    private boolean supportsShopItems() {
        try {
            Class.forName("com.rogih.kingdoms.shop.ShopItem", false, plugin.getClass().getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError ignored) {
            return false;
        }
    }
    private boolean supportsMissionApi() {
        try {
            ClassLoader loader = plugin.getClass().getClassLoader();
            Class.forName("com.rogih.kingdoms.missions.MissionDefinition", false, loader);
            Class.forName("com.rogih.kingdoms.missions.MissionCategory", false, loader);
            return plugin.getMissionManager() != null;
        } catch (ClassNotFoundException | LinkageError ignored) {
            return false;
        }
    }
    private static com.rogih.kingdoms.shop.ShopCategory safeCategory(String id) {
        try { return com.rogih.kingdoms.shop.ShopCategory.valueOf(id); } catch (Exception ignored) { return null; }
    }
    private String credits(Player player, boolean pt) {
        double amount = plugin.getCreditManager() == null ? 0 : plugin.getCreditManager().getBalance(player.getUniqueId());
        return (pt ? "Créditos: " : "Credits: ") + moneyText(amount);
    }
    private static String moneyText(double amount) { return new java.text.DecimalFormat("#,##0.##").format(amount); }
    private static String durationShort(long seconds) {
        long safe = Math.max(0, seconds);
        long days = safe / 86400L; safe %= 86400L;
        long hours = safe / 3600L; safe %= 3600L;
        long minutes = safe / 60L;
        if (days > 0) return days + "d " + hours + "h";
        if (hours > 0) return hours + "h " + minutes + "m";
        return minutes + "m";
    }

    boolean openPlayerWorldsFallback(Player player) {
        if (player == null || !player.isOnline()) return false;
        boolean bedrock = isBedrockViewer(player);
        if (!bedrock) return openWorlds(player);
        // This helper is only the drawing route; native form entrypoints use the
        // BedrockFormsManager when the explicit backend module is disabled.
        return bedrockUsesDrawnUi() && openWorlds(player);
    }

    boolean openAdminMenu(Player player) {
        if (!isAdminViewer(player)) return false;
        syncAdminSettings(player, "admin_menu_1");
        return open(player, ADMIN_MENU_ID);
    }

    boolean bedrockUsesDrawnUi() {
        BedrockFormsManager forms = plugin.getBedrockFormsManager();
        return plugin.isBedrockUiBackendEnabled()
                || forms == null
                || !forms.isLocalFormsIntegrationAvailable();
    }

    boolean isBedrockViewer(Player player) {
        return player != null && ((plugin.getBedrockFormsManager() != null
                && plugin.getBedrockFormsManager().isBedrockPlayer(player))
                || plugin.matchesBedrockNamePrefix(player.getName()));
    }

    /** Routes native forms only when bedrockuibackend is disabled. */
    boolean openNativeBedrockForm(Player player, Consumer<BedrockFormsManager> openForm) {
        BedrockFormsManager forms = plugin.getBedrockFormsManager();
        if (forms == null) {
            player.sendMessage(plugin.tr("menu.bedrock_forms_unavailable"));
            return true;
        }
        if (plugin.isBedrockProxyEnabled()) {
            forms.checkProxyFormsBridge(player, available -> {
                if (!player.isOnline()) return;
                if (available) openForm.accept(forms);
                else player.sendMessage(plugin.tr("menu.bedrock_forms_unavailable"));
            });
        } else if (forms.isLocalFormsIntegrationAvailable()) {
            openForm.accept(forms);
        } else {
            player.sendMessage(plugin.tr("menu.bedrock_forms_unavailable"));
        }
        return true;
    }

    private boolean open(Player player, String id) {
        return open(player, id, Map.of());
    }

    private boolean open(Player player, String id, Map<String, String> values) {
        if (api == null || player == null || !player.isOnline()) return false;

        // Geyser translates Java dialogs for Bedrock; Bedrock clients do not need
        // the DialogEngine's Java-only resource pack to receive the form.
        if (isBedrockViewer(player)) {
            return openDirect(player, id, values);
        }

        JavaResourcePackManager packs = plugin.getJavaResourcePackManager();
        JavaResourcePackManager.AdditionalPack currentPack = cachedDialogPack;
        if (packs != null && (!isCachedDialogPackCurrent(currentPack)
                || !packs.hasLoadedAdditionalPack(player.getUniqueId(), currentPack.id(), currentPack.sha1()))) {
            pendingDialogOpens.put(player.getUniqueId(), new PendingDialogOpen(id, values,
                    System.currentTimeMillis() + 60_000L));
            startPendingDialogTask();
            return true;
        }
        return openDirect(player, id, values);
    }

    private boolean isCachedDialogPackCurrent(JavaResourcePackManager.AdditionalPack pack) {
        if (pack == null || drawnPack == null || drawnPackSha1 == null) return false;
        try {
            return pack.sha1().equalsIgnoreCase(String.valueOf(drawnPackSha1.get(drawnPack)));
        } catch (IllegalAccessException ignored) {
            return false;
        }
    }

    private boolean openDirect(Player player, String id, Map<String, String> values) {
        try {
            Object result = invokeApi("open", new Class<?>[]{Player.class, String.class, Map.class}, player, id, values);
            return Boolean.TRUE.equals(result);
        } catch (ReflectiveOperationException ex) {
            context.logger().warning("Falha ao abrir DialogEngine '" + id + "': " + rootMessage(ex));
            return false;
        }
    }

    private void startPendingDialogTask() {
        if (pendingDialogTask != null) return;
        pendingDialogTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            if (pendingDialogOpens.isEmpty()) {
                pendingDialogTask.cancel();
                pendingDialogTask = null;
                return;
            }
            JavaResourcePackManager packs = plugin.getJavaResourcePackManager();
            JavaResourcePackManager.AdditionalPack pack = cachedDialogPack;
            if (packs == null || !isCachedDialogPackCurrent(pack)) return;
            long now = System.currentTimeMillis();
            var iterator = pendingDialogOpens.entrySet().iterator();
            while (iterator.hasNext()) {
                var entry = iterator.next();
                Player player = Bukkit.getPlayer(entry.getKey());
                PendingDialogOpen pending = entry.getValue();
                if (player == null || !player.isOnline()) {
                    iterator.remove();
                    continue;
                }
                if (packs.hasLoadedAdditionalPack(player.getUniqueId(), pack.id(), pack.sha1())) {
                    openDirect(player, pending.dialogId, pending.values);
                    iterator.remove();
                    continue;
                }
                if (now >= pending.deadline) {
                    player.sendMessage(plugin.getConfig().getString("language", "pt-BR").toLowerCase(Locale.ROOT).startsWith("en")
                            ? "§eThe DialogEngine screen pack is still loading. Try opening the menu again shortly."
                            : "§eO pack visual do DialogEngine ainda está carregando. Tente abrir o menu novamente em instantes.");
                    iterator.remove();
                    continue;
                }
                if (!pending.sending && !packs.hasActiveResourcePackSequence(player.getUniqueId())) {
                    pending.sending = true;
                    pending.attempts++;
                    boolean sent = packs.sendAdditionalPacks(player, ignored -> {
                        pending.sending = false;
                        if (!packs.hasLoadedAdditionalPack(player.getUniqueId(), pack.id(), pack.sha1())
                                && pending.attempts >= 2) {
                            pendingDialogOpens.remove(player.getUniqueId());
                            player.sendMessage(plugin.getConfig().getString("language", "pt-BR").toLowerCase(Locale.ROOT).startsWith("en")
                                    ? "§eThe DialogEngine screen pack did not finish loading. Reconnect and try again."
                                    : "§eO pack visual do DialogEngine não terminou de carregar. Reconecte e tente novamente.");
                        }
                    });
                    if (!sent) pending.sending = false;
                }
            }
        }, 1L, 10L);
    }

    private boolean openWorlds(Player player, int page) {
        if (api == null || player == null || !player.isOnline()) return false;
        List<WorldInfo> worlds = worldRows();
        int pageCount = Math.max(1, (worlds.size() + 5) / 6);
        int safePage = Math.floorMod(page, pageCount);
        Map<String, String> values = pageValues(player, worlds, safePage, pageCount);
        return open(player, WORLDS_ID, values);
    }

    private void registerActions() throws ReflectiveOperationException {
        Class<?> handler = engineLoader.loadClass("ai.resourcepack.dialogs.api.ActionHandler");
        Object worldAction = Proxy.newProxyInstance(engineLoader, new Class<?>[]{handler}, (proxy, method, args) -> {
            if (method.getName().equals("run") && args != null && args.length == 2) {
                Object click = args[0];
                Class<?> clickContext = engineLoader.loadClass("ai.resourcepack.dialogs.api.ClickContext");
                Player player = (Player) clickContext.getMethod("viewer").invoke(click);
                if (teleport(player, String.valueOf(args[1]).trim())) {
                    clickContext.getMethod("close").invoke(click);
                } else {
                    // An unavailable/blocked card is informational. A drawn dialog
                    // otherwise closes automatically when its action does nothing.
                    clickContext.getMethod("stop").invoke(click);
                }
                return null;
            }
            return objectMethod(proxy, method, args);
        });
        Object refreshAction = Proxy.newProxyInstance(engineLoader, new Class<?>[]{handler}, (proxy, method, args) -> {
            if (method.getName().equals("run") && args != null && args.length == 2) {
                Object click = args[0];
                Class<?> clickContext = engineLoader.loadClass("ai.resourcepack.dialogs.api.ClickContext");
                Player player = (Player) clickContext.getMethod("viewer").invoke(click);
                int page = parsePage(clickContext.getMethod("get", String.class).invoke(click, "world_page"));
                refreshWorldPage(click, player, page);
                return null;
            }
            return objectMethod(proxy, method, args);
        });
        Object pageAction = Proxy.newProxyInstance(engineLoader, new Class<?>[]{handler}, (proxy, method, args) -> {
            if (method.getName().equals("run") && args != null && args.length == 2) {
                Object click = args[0];
                Class<?> clickContext = engineLoader.loadClass("ai.resourcepack.dialogs.api.ClickContext");
                Player player = (Player) clickContext.getMethod("viewer").invoke(click);
                int current = parsePage(clickContext.getMethod("get", String.class).invoke(click, "world_page"));
                int delta = String.valueOf(args[1]).toLowerCase(Locale.ROOT).contains("next") ? 1 : -1;
                refreshWorldPage(click, player, current + delta);
                return null;
            }
            return objectMethod(proxy, method, args);
        });
        Object playerAction = Proxy.newProxyInstance(engineLoader, new Class<?>[]{handler}, (proxy, method, args) -> {
            if (method.getName().equals("run") && args != null && args.length == 2) {
                Object click = args[0];
                Class<?> clickContext = engineLoader.loadClass("ai.resourcepack.dialogs.api.ClickContext");
                Player player = (Player) clickContext.getMethod("viewer").invoke(click);
                handlePlayerAction(click, clickContext, player, String.valueOf(args[1]));
                return null;
            }
            return objectMethod(proxy, method, args);
        });
        Object adminTabAction = Proxy.newProxyInstance(engineLoader, new Class<?>[]{handler}, (proxy, method, args) -> {
            if (method.getName().equals("run") && args != null && args.length == 2) {
                Object click = args[0];
                String target = String.valueOf(args[1]).trim().toLowerCase(Locale.ROOT);
                if (!target.matches("admin_menu_[1-8]")) return null;
                Class<?> clickContext = engineLoader.loadClass("ai.resourcepack.dialogs.api.ClickContext");
                Player player = (Player) clickContext.getMethod("viewer").invoke(click);
                syncAdminSettings(player, target);
                clickContext.getMethod("open", String.class, Map.class)
                        .invoke(click, NAMESPACE + ":" + target, Map.of());
                return null;
            }
            return objectMethod(proxy, method, args);
        });
        invokeApi("registerAction", new Class<?>[]{Plugin.class, String.class, handler}, plugin, "dialogengine:world", worldAction);
        invokeApi("registerAction", new Class<?>[]{Plugin.class, String.class, handler}, plugin, "dialogengine:refresh", refreshAction);
        invokeApi("registerAction", new Class<?>[]{Plugin.class, String.class, handler}, plugin, "dialogengine:page", pageAction);
        invokeApi("registerAction", new Class<?>[]{Plugin.class, String.class, handler}, plugin, "dialogengine:player", playerAction);
        invokeApi("registerAction", new Class<?>[]{Plugin.class, String.class, handler}, plugin, "dialogengine:admin_tab", adminTabAction);
        Object adminEditAction = Proxy.newProxyInstance(engineLoader, new Class<?>[]{handler}, (proxy, method, args) -> {
            if (method.getName().equals("run") && args != null && args.length == 2) {
                Object click = args[0];
                String key = String.valueOf(args[1]).trim();
                String path = adminTextPath(key);
                if (path == null) return null;
                Class<?> clickContext = engineLoader.loadClass("ai.resourcepack.dialogs.api.ClickContext");
                Player player = (Player) clickContext.getMethod("viewer").invoke(click);
                if (!isAdminViewer(player)) return null;
                String initial = switch (key) {
                    case "preview_backup_secret", "preview_backup_bucket_id" -> "";
                    case "preview_travel_rtp_radius" -> plugin.getConfig().getInt("rtp.minRadius", 200)
                            + "," + plugin.getConfig().getInt("rtp.maxRadius", 500);
                    case "preview_travel_homes_limits" -> plugin.getConfig().getInt("homes.defaultLimit", 2)
                            + "," + plugin.getConfig().getInt("homes.vipLimit", 4);
                    case "preview_cargo_din_mico_selecionado" -> String.join(", ",
                            plugin.getCargoManager() == null ? List.of() : plugin.getCargoManager().getCommandCargoKeys());
                    case "preview_dynamic_vip_rank_glyph" -> {
                        String selected = selectedAdminCargo.getOrDefault(player.getUniqueId(), "");
                        yield selected.isBlank() || plugin.getCargoManager() == null ? ""
                                : plugin.getCargoManager().getDisplayGlyph(selected);
                    }
                    case "preview_dynamic_cargo_key_id" -> {
                        String selected = selectedAdminCargo.getOrDefault(player.getUniqueId(), "");
                        yield selected.isBlank() ? "" : plugin.getConfig().getString("cargoRewards.roles." + selected + ".key", "");
                    }
                    default -> plugin.getConfig().getString(path, "");
                };
                String returnDialog = String.valueOf(clickContext.getMethod("dialogId").invoke(click));
                clickContext.getMethod("open", String.class, Map.class).invoke(click,
                        NAMESPACE + ":admin_input", Map.of("admin_key", key, "admin_label", adminTextLabel(key),
                                "admin_current", initial, "admin_return_dialog", returnDialog));
                return null;
            }
            return objectMethod(proxy, method, args);
        });
        invokeApi("registerAction", new Class<?>[]{Plugin.class, String.class, handler}, plugin, "dialogengine:admin_edit", adminEditAction);
        registerAdminSettingsListener();
        registerAdminInputListener();
    }

    private void handlePlayerAction(Object click, Class<?> clickContext, Player player, String raw) throws ReflectiveOperationException {
        if (player == null || !player.isOnline()) return;
        String[] parts = raw == null ? new String[0] : raw.trim().split("\\s+", 3);
        if (parts.length == 0) return;
        String op = parts[0].toLowerCase(Locale.ROOT);
        String value = parts.length > 1 ? parts[1] : "";
        switch (op) {
            case "close" -> clickContext.getMethod("close").invoke(click);
            case "creditshop" -> {
                if (plugin.getExclusiveShopManager() == null || !plugin.getExclusiveShopManager().isExclusiveShopEnabled()) {
                    player.sendMessage(org.bukkit.ChatColor.RED + (isPortuguese(player)
                            ? "A Loja de Créditos está indisponível neste servidor."
                            : "The Credit Store is unavailable on this server."));
                    clickContext.getMethod("stop").invoke(click);
                } else {
                    player.setMetadata("aura_dialog_category", new org.bukkit.metadata.FixedMetadataValue(plugin,
                            com.rogih.kingdoms.shop.ShopCategory.LOJA_VIP.name()));
                    openPlayerScreenFromClick(clickContext, click, player, "shopcat", 0);
                }
            }
            case "noop" -> clickContext.getMethod("stop").invoke(click);
            case "shop", "homes", "warps", "missions", "rules" -> openPlayerScreenFromClick(clickContext, click, player, op, 0);
            case "shopcat" -> {
                player.setMetadata("aura_dialog_category", new org.bukkit.metadata.FixedMetadataValue(plugin, value));
                openPlayerScreenFromClick(clickContext, click, player, "shopcat", 0);
            }
            case "product" -> {
                player.setMetadata("aura_dialog_product", new org.bukkit.metadata.FixedMetadataValue(plugin, value));
                player.setMetadata("aura_dialog_quantity", new org.bukkit.metadata.FixedMetadataValue(plugin, "1"));
                openPlayerScreenFromClick(clickContext, click, player, "product", 0);
            }
            case "missioncat" -> {
                player.setMetadata("aura_dialog_mission_category", new org.bukkit.metadata.FixedMetadataValue(plugin, value));
                openPlayerScreenFromClick(clickContext, click, player, "missioncat", 0);
            }
            case "page" -> {
                int page = 0;
                try { page = Integer.parseInt(parts.length > 2 ? parts[2] : "0"); } catch (NumberFormatException ignored) { }
                String screen = value;
                if (screen.equals("shopcat")) {
                    Object category = clickContext.getMethod("get", String.class).invoke(click, "player_category");
                    if (category != null && !String.valueOf(category).isBlank()) player.setMetadata("aura_dialog_category",
                            new org.bukkit.metadata.FixedMetadataValue(plugin, String.valueOf(category)));
                }
                if (screen.equals("missioncat")) {
                    Object category = clickContext.getMethod("get", String.class).invoke(click, "player_mission_category");
                    if (category != null && !String.valueOf(category).isBlank()) player.setMetadata("aura_dialog_mission_category",
                            new org.bukkit.metadata.FixedMetadataValue(plugin, String.valueOf(category)));
                }
                PlayerScreen data = buildPlayerScreen(player, screen, page);
                for (Map.Entry<String, String> entry : data.values.entrySet()) {
                    clickContext.getMethod("set", String.class, String.class).invoke(click, entry.getKey(), entry.getValue());
                }
                clickContext.getMethod("refresh").invoke(click);
            }
            case "back" -> {
                String current = String.valueOf(clickContext.getMethod("get", String.class).invoke(click, "player_screen"));
                String parent = switch (current) {
                    case "shopcat" -> "shop";
                    case "product" -> "shopcat";
                    case "missioncat" -> "missions";
                    default -> "main";
                };
                openPlayerScreenFromClick(clickContext, click, player, parent, 0);
            }
            case "home" -> {
                player.performCommand("home " + value);
                clickContext.getMethod("close").invoke(click);
            }
            case "warp" -> {
                player.performCommand("warp " + value);
                clickContext.getMethod("close").invoke(click);
            }
            case "tpa" -> {
                if (value.isBlank()) {
                    openPlayerScreenFromClick(clickContext, click, player, "tpa", 0);
                } else {
                    player.performCommand("tpa " + value);
                    clickContext.getMethod("close").invoke(click);
                }
            }
            case "buy", "sell" -> {
                if (plugin.getShopManager() == null || !supportsShopItems()) {
                    player.sendMessage(org.bukkit.ChatColor.RED + (isPortuguese(player)
                            ? "A loja requer uma versão mais recente do AuraEssentials."
                            : "The shop requires a newer AuraEssentials version."));
                    clickContext.getMethod("stop").invoke(click);
                    return;
                }
                var item = plugin.getShopManager().getItemById(value);
                if (item == null) return;
                int amount = 1;
                try { if (parts.length > 2) amount = Math.max(1, Integer.parseInt(parts[2])); }
                catch (NumberFormatException ignored) { }
                String error = op.equals("buy") ? plugin.getShopManager().buy(player, item, amount)
                        : plugin.getShopManager().sell(player, item, amount);
                if (error != null && !error.isBlank()) player.sendMessage(org.bukkit.ChatColor.RED + error);
                else player.sendMessage(org.bukkit.ChatColor.GREEN + (isPortuguese(player)
                        ? (op.equals("buy") ? "Compra concluída." : "Venda concluída.")
                        : (op.equals("buy") ? "Purchase complete." : "Sale complete.")));
                String current = String.valueOf(clickContext.getMethod("get", String.class).invoke(click, "player_screen"));
                if (current.equals("shopcat")) openPlayerScreenFromClick(clickContext, click, player, "shopcat", 0);
                else openPlayerScreenFromClick(clickContext, click, player, "product", 0);
            }
            case "quantity" -> {
                int quantity;
                try { quantity = Integer.parseInt(value); }
                catch (NumberFormatException ignored) { quantity = 1; }
                if (!java.util.Set.of(1, 16, 32, 64).contains(quantity)) quantity = 1;
                player.setMetadata("aura_dialog_quantity", new org.bukkit.metadata.FixedMetadataValue(plugin, String.valueOf(quantity)));
                PlayerScreen data = buildPlayerScreen(player, "product", 0);
                for (Map.Entry<String, String> entry : data.values.entrySet()) {
                    clickContext.getMethod("set", String.class, String.class).invoke(click, entry.getKey(), entry.getValue());
                }
                clickContext.getMethod("refresh").invoke(click);
            }
            case "buy-selected", "sell-selected" -> {
                if (plugin.getShopManager() == null || !supportsShopItems()) {
                    clickContext.getMethod("stop").invoke(click);
                    return;
                }
                String itemId = player.getMetadata("aura_dialog_product").isEmpty() ? ""
                        : player.getMetadata("aura_dialog_product").get(0).asString();
                var item = plugin.getShopManager().getItemById(itemId);
                if (item == null) return;
                int amount = 1;
                try {
                    if (!player.getMetadata("aura_dialog_quantity").isEmpty())
                        amount = Math.max(1, Integer.parseInt(player.getMetadata("aura_dialog_quantity").get(0).asString()));
                } catch (NumberFormatException ignored) { }
                String error = op.equals("buy-selected") ? plugin.getShopManager().buy(player, item, amount)
                        : plugin.getShopManager().sell(player, item, amount);
                if (error != null && !error.isBlank()) player.sendMessage(org.bukkit.ChatColor.RED + error);
                else player.sendMessage(org.bukkit.ChatColor.GREEN + (isPortuguese(player)
                        ? (op.equals("buy-selected") ? "Compra concluída." : "Venda concluída.")
                        : (op.equals("buy-selected") ? "Purchase complete." : "Sale complete.")));
                openPlayerScreenFromClick(clickContext, click, player, "product", 0);
            }
            case "mission" -> {
                String missionId = value;
                String action = parts.length > 2 ? parts[2] : "unavailable";
                if (plugin.getMissionManager() != null && action.equals("activate")) {
                    if (!plugin.getMissionManager().activateMission(player, missionId)) player.sendMessage(plugin.tr("commands.missoes.activate_failed"));
                } else if (plugin.getMissionManager() != null && action.equals("cancel")) {
                    if (!plugin.getMissionManager().cancelActiveMission(player)) player.sendMessage(plugin.tr("commands.cancelar.no_active_mission"));
                }
                openPlayerScreenFromClick(clickContext, click, player, "missioncat", 0);
            }
            case "activate" -> {
                if (plugin.getMissionManager() != null) {
                    if (!plugin.getMissionManager().activateMission(player, value)) player.sendMessage(plugin.tr("commands.missoes.activate_failed"));
                }
                openPlayerScreenFromClick(clickContext, click, player, "missioncat", 0);
            }
            case "cancel_mission" -> {
                if (plugin.getMissionManager() != null && !plugin.getMissionManager().cancelActiveMission(player)) {
                    player.sendMessage(plugin.tr("commands.cancelar.no_active_mission"));
                } else if (plugin.getMissionManager() != null) {
                    player.sendMessage(plugin.tr("commands.cancelar.cancelled"));
                }
                openPlayerScreenFromClick(clickContext, click, player, "missioncat", 0);
            }
            default -> clickContext.getMethod("stop").invoke(click);
        }
    }

    private void openPlayerScreenFromClick(Class<?> clickContext, Object click, Player player, String screen, int page)
            throws ReflectiveOperationException {
        PlayerScreen data = buildPlayerScreen(player, screen, page);
        clickContext.getMethod("open", String.class, Map.class).invoke(click, playerDialogId(screen), data.values);
    }

    private static String playerDialogId(String screen) {
        String dialog = switch (screen) {
            case "main" -> "player_main";
            case "shop" -> "player_shop";
            case "shopcat" -> "player_shop_category";
            case "product" -> "player_product";
            case "homes" -> "player_homes";
            case "warps" -> "player_warps";
            case "missions" -> "player_missions";
            case "missioncat" -> "player_mission_list";
            case "rules" -> "player_rules";
            case "tpa" -> "player_tpa";
            default -> "player_list";
        };
        return NAMESPACE + ":" + dialog;
    }

    /**
     * Drawn-dialog settings are stored per player by DialogEngine. Mirror the
     * actual server values when an admin opens the menu and whenever they move
     * between tabs, then apply setting changes back to the live managers.
     */
    private void syncAdminSettings(Player player, String dialogId) {
        if (api == null || player == null) return;
        Map<String, String> values = new LinkedHashMap<>();
        if (plugin.getModuleToggleManager() != null) {
            Map<String, String> modules = Map.ofEntries(
                    Map.entry("preview_discord", "discord"), Map.entry("preview_chat", "chat"),
                    Map.entry("preview_login", "login"), Map.entry("preview_loja", "loja"),
                    Map.entry("preview_miss_es", "missao"), Map.entry("preview_terreno", "terreno"),
                    Map.entry("preview_prote_o", "protecao"), Map.entry("preview_npcs", "npc"),
                    Map.entry("preview_hologramas", "holograma"), Map.entry("preview_tpa", "tpa"),
                    Map.entry("preview_back", "back"), Map.entry("preview_skin", "skin"),
                    Map.entry("preview_alterar_nick", "mudarnick"), Map.entry("preview_limpeza_de_itens", "clearlag"),
                    Map.entry("preview_coleta_autom_tica", "autopickup"), Map.entry("preview_world_border", "border"),
                    Map.entry("preview_itens_bloqueados", "blocked_items"), Map.entry("preview_combat_log", "combatlog"),
                    Map.entry("preview_duelo", "duelo"), Map.entry("preview_estado_de_pvp", "pvp_state"),
                    Map.entry("preview_cl", "cla"), Map.entry("preview_cargos_vip", "vip_cargo"),
                    Map.entry("preview_warps", "warp"), Map.entry("preview_rtp", "rtp"),
                    Map.entry("preview_homes", "sethome"), Map.entry("preview_kits", "kit"),
                    Map.entry("preview_regras", "regras"), Map.entry("preview_ajuda", "ajuda"),
                    Map.entry("preview_saldo_e_pagamentos", "saldo_pix"), Map.entry("preview_ferramenta_de_admin", "graveto"),
                    Map.entry("preview_vanish", "vanish"), Map.entry("preview_bedrock_ui_backend", "bedrockuibackend"),
                    Map.entry("preview_loja_jogador", "shop_chest"), Map.entry("preview_caixas", "caixa"),
                    Map.entry("preview_chaves_timer", "keys_timer"), Map.entry("preview_lobby_spawn", "lobby_spawn"),
                    Map.entry("preview_terrain_module", "terreno"), Map.entry("preview_cl_module", "cla"),
                    Map.entry("preview_shop_module", "loja"), Map.entry("preview_npc_module", "npc"),
                    Map.entry("preview_hologram_module", "holograma"), Map.entry("preview_travel_rtp_module", "rtp"),
                    Map.entry("preview_travel_tpa_module", "tpa"));
            modules.forEach((setting, module) -> values.put(setting,
                    Boolean.toString(plugin.getModuleToggleManager().isEnabled(module))));
        }
        values.put(compactSettingName("preview_nether_portal_block"), Boolean.toString(plugin.isNetherPortalBlocked()));
        values.put(compactSettingName("preview_nether_access_block"), Boolean.toString(plugin.isNetherAccessBlocked()));
        values.put(compactSettingName("preview_end_access_block"), Boolean.toString(plugin.isEndAccessBlocked()));
        values.put(compactSettingName("preview_world_end_protected"), Boolean.toString(plugin.isEndBlocked()));
        values.put(compactSettingName("preview_travel_home_dimensions"), Boolean.toString(
                plugin.getConfig().getBoolean("homes.useDimensions.overworld", true)
                        && plugin.getConfig().getBoolean("homes.useDimensions.nether", true)
                        && plugin.getConfig().getBoolean("homes.useDimensions.end", true)));
        String selectedCargo = selectedAdminCargo.getOrDefault(player.getUniqueId(), "");
        values.put(compactSettingName("preview_cargo_din_mico_selecionado"), selectedCargo);
        if (!selectedCargo.isBlank()) {
            values.put(compactSettingName("preview_dynamic_vip_rank_glyph"), plugin.getCargoManager() == null
                    ? "" : plugin.getCargoManager().getDisplayGlyph(selectedCargo));
            values.put(compactSettingName("preview_dynamic_cargo_key_id"),
                    plugin.getConfig().getString("cargoRewards.roles." + selectedCargo + ".key", ""));
        }
        for (Map.Entry<String, String> entry : adminSettingPaths().entrySet()) {
            if (!plugin.getConfig().contains(entry.getValue())) continue;
            Object value = plugin.getConfig().get(entry.getValue());
            if (value != null) values.put(compactSettingName(entry.getKey()), String.valueOf(value));
        }
        values.put(compactSettingName("preview_evento_entrada_e_sa_da"), Boolean.toString(
                plugin.getConfig().getBoolean("discordLink.events.join", true)
                        && plugin.getConfig().getBoolean("discordLink.events.quit", true)));
        values.put(compactSettingName("preview_evento_conquistas_e_mortes"), Boolean.toString(
                plugin.getConfig().getBoolean("discordLink.events.advancements", true)
                        && plugin.getConfig().getBoolean("discordLink.events.deaths", true)));
        values.put(compactSettingName("preview_evento_in_cio_e_parada"), Boolean.toString(
                plugin.getConfig().getBoolean("discordLink.events.serverStart", true)
                        && plugin.getConfig().getBoolean("discordLink.events.serverStop", true)));
        List<String> activeSettings = adminSettingsByDialog.getOrDefault(dialogId, List.of());
        for (String setting : allAdminSettingNames()) {
            if (activeSettings.contains(setting)) continue;
            try {
                invokeApi("setSetting", new Class<?>[]{Player.class, String.class, String.class}, player, setting, (Object) null);
            } catch (ReflectiveOperationException ex) {
                context.logger().warning("Nao foi possivel limpar opcao ADMIN antiga " + setting + ": " + rootMessage(ex));
            }
        }
        for (Map.Entry<String, String> entry : values.entrySet()) {
            if (!activeSettings.contains(entry.getKey())) continue;
            try {
                invokeApi("setSetting", new Class<?>[]{Player.class, String.class, String.class}, player, entry.getKey(), entry.getValue());
            } catch (ReflectiveOperationException ex) {
                context.logger().warning("Nao foi possivel sincronizar a opcao ADMIN " + entry.getKey() + ": " + rootMessage(ex));
            }
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void registerAdminSettingsListener() {
        for (String eventName : List.of("ai.resourcepack.dialogs.api.event.DialogSettingChangeEvent")) {
            try {
                Class<?> rawEventType = engineLoader.loadClass(eventName);
                if (!Event.class.isAssignableFrom(rawEventType)) continue;
                Class<? extends Event> eventType = (Class<? extends Event>) rawEventType;
                EventExecutor executor = (listener, event) -> applyAdminSettingChange(event);
                Bukkit.getPluginManager().registerEvent(eventType, settingsListener, EventPriority.MONITOR,
                        executor, plugin, true);
                return;
            } catch (Throwable ex) {
                context.logger().warning("Nao foi possivel registrar a ponte de configuracao ADMIN do DialogEngine: " + rootMessage(ex));
            }
        }
    }

    private void applyAdminSettingChange(Event event) {
        try {
            String dialogId = String.valueOf(event.getClass().getMethod("getDialogId").invoke(event));
            if (!dialogId.startsWith(NAMESPACE + ":admin_menu_")) return;
            String name = canonicalSettingName(String.valueOf(event.getClass().getMethod("getName").invoke(event)));
            Object rawValue = event.getClass().getMethod("getNewValue").invoke(event);
            String value = String.valueOf(rawValue);
            Player player = (Player) event.getClass().getMethod("getPlayer").invoke(event);
            if (!isAdminViewer(player)) return;
            if (name.startsWith("preview_")) {
                String module = moduleKeyForSetting(name);
                if (module != null) {
                    plugin.getModuleToggleManager().setEnabled(module, Boolean.parseBoolean(value));
                    return;
                }
            }
            switch (name) {
                case "preview_nether_portal_block", "preview_nether_access_block" ->
                        plugin.setNetherAccessBlocked(Boolean.parseBoolean(value));
                case "preview_end_access_block" -> plugin.setEndAccessBlocked(Boolean.parseBoolean(value));
                case "preview_world_end_protected" -> plugin.setEndBlocked(Boolean.parseBoolean(value));
                case "preview_backup_provider" -> {
                    plugin.getConfig().set("backup.provider",
                            value.equalsIgnoreCase("Backblaze B2") ? "backblaze-b2" : value);
                    plugin.saveConfig();
                    if (plugin.getBackupManager() != null) plugin.getBackupManager().startSchedule();
                }
                case "preview_pol_tica_individual_de_kit" -> {
                    boolean singleUse = value.equalsIgnoreCase("Resgate único")
                            || value.equalsIgnoreCase("single use");
                    plugin.getConfig().set("vipKit.singleUsePerVip", singleUse);
                    plugin.saveConfig();
                }
                case "preview_travel_home_dimensions" -> {
                    boolean enabled = Boolean.parseBoolean(value);
                    plugin.getConfig().set("homes.useDimensions.overworld", enabled);
                    plugin.getConfig().set("homes.useDimensions.nether", enabled);
                    plugin.getConfig().set("homes.useDimensions.end", enabled);
                    plugin.saveConfig();
                }
                case "preview_evento_entrada_e_sa_da" -> setConfigValues(Map.of(
                        "discordLink.events.join", value, "discordLink.events.quit", value));
                case "preview_evento_conquistas_e_mortes" -> setConfigValues(Map.of(
                        "discordLink.events.advancements", value, "discordLink.events.deaths", value));
                case "preview_evento_in_cio_e_parada" -> setConfigValues(Map.of(
                        "discordLink.events.serverStart", value, "discordLink.events.serverStop", value));
                default -> applyMappedAdminSetting(name, value);
            }
        } catch (Throwable ex) {
            context.logger().warning("Falha ao aplicar opcao ADMIN do DialogEngine: " + rootMessage(ex));
        }
    }

    private void applyMappedAdminSetting(String name, String value) {
        String path = adminSettingPaths().get(name);
        if (path == null || value == null || !plugin.getConfig().contains(path)) return;
        if (path.startsWith("modules.enabled.")) {
            String module = path.substring("modules.enabled.".length());
            plugin.getModuleToggleManager().setEnabled(module, Boolean.parseBoolean(value));
            return;
        }
        Object current = plugin.getConfig().get(path);
        Object parsed = parseLike(current, value);
        if (parsed == null) return;
        plugin.getConfig().set(path, parsed);
        plugin.saveConfig();
        if (path.startsWith("borders.")) {
            if (plugin.getBorderManager() != null) plugin.getBorderManager().loadAndApply();
        } else if (path.startsWith("holograma.") && plugin.getHologramManager() != null) {
            plugin.getHologramManager().reloadGlobalSettings();
        } else if (path.startsWith("shop.") && plugin.getShopManager() != null) {
            plugin.getShopManager().reload();
        } else if (path.equals("language") && plugin.getTranslationManager() != null) {
            plugin.getTranslationManager().reload();
        } else if (path.equals("spawn-world") && plugin.getWorldSpawnListener() != null) {
            plugin.getWorldSpawnListener().syncRespawnWorld();
        } else if (path.startsWith("backup.") && plugin.getBackupManager() != null) {
            plugin.getBackupManager().startSchedule();
        } else if (path.startsWith("auth.") && plugin.getAuthConfig() != null) {
            plugin.getAuthConfig().reload();
        } else if (path.startsWith("npc.") && plugin.getNpcManager() != null) {
            plugin.getNpcManager().reloadGlobalSettings();
        } else if (path.startsWith("endControl.") && plugin.getEndPortalListener() != null) {
            plugin.getEndPortalListener().reloadSettings();
        }
    }

    private void setConfigValues(Map<String, String> paths) {
        for (Map.Entry<String, String> entry : paths.entrySet()) {
            if (plugin.getConfig().contains(entry.getKey())) {
                plugin.getConfig().set(entry.getKey(), Boolean.parseBoolean(entry.getValue()));
            }
        }
        plugin.saveConfig();
    }

    private Object parseLike(Object current, String raw) {
        if (current instanceof Boolean) return Boolean.parseBoolean(raw);
        if (current instanceof Integer) {
            try { return Integer.parseInt(raw); } catch (NumberFormatException ex) { return null; }
        }
        if (current instanceof Long) {
            try { return Long.parseLong(raw); } catch (NumberFormatException ex) { return null; }
        }
        if (current instanceof Number) {
            try { return Double.parseDouble(raw); } catch (NumberFormatException ex) { return null; }
        }
        return raw;
    }

    private String compactSettingName(String name) {
        if (name.length() <= 32) return name;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1").digest(name.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte value : digest) hex.append(String.format(Locale.ROOT, "%02x", value));
            return "adm_" + hex.substring(0, 12);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-1 unavailable", impossible);
        }
    }

    private String canonicalSettingName(String incoming) {
        return adminSettingAliases.getOrDefault(incoming, incoming);
    }

    private void loadAdminSettingGroups() throws IOException {
        adminSettingsByDialog.clear();
        try (InputStream input = resource("drawn/admin-settings.txt")) {
            for (String line : new String(input.readAllBytes(), StandardCharsets.UTF_8).split("\\R")) {
                int separator = line.indexOf('=');
                if (separator <= 0) continue;
                String dialog = line.substring(0, separator).trim();
                List<String> settings = new ArrayList<>();
                String raw = line.substring(separator + 1).trim();
                if (!raw.isBlank()) for (String name : raw.split(",")) {
                    String setting = name.trim();
                    if (!setting.isBlank() && setting.length() <= 32) settings.add(setting);
                }
                adminSettingsByDialog.put(dialog, List.copyOf(settings));
            }
        }
        adminSettingAliases.clear();
        try (InputStream input = resource("drawn/admin-setting-aliases.txt")) {
            for (String line : new String(input.readAllBytes(), StandardCharsets.UTF_8).split("\\R")) {
                int separator = line.indexOf('=');
                if (separator <= 0) continue;
                adminSettingAliases.put(line.substring(0, separator).trim(), line.substring(separator + 1).trim());
            }
        }
    }

    private Set<String> allAdminSettingNames() {
        Set<String> names = new HashSet<>();
        adminSettingsByDialog.values().forEach(names::addAll);
        return names;
    }

    private Map<String, String> adminSettingPaths() {
        return Map.ofEntries(
                Map.entry("preview_authentication_mode", "auth.mode"), Map.entry("preview_premium_check", "auth.premium-check"),
                Map.entry("preview_premium_nick_protection", "auth.blockUnverifiedMojangNick"),
                Map.entry("preview_multi_account_limit", "multiAccount.maxAccountsPerIp"), Map.entry("preview_auraclient_requirement", "modGate.requireAuraClient"),
                Map.entry("preview_fallback_para_conta_n_o_premium", "auth.pirate-fallback"),
                Map.entry("preview_backend_de_proxy", "auth.proxy-backend"),
                Map.entry("preview_cl_max_members", "cla.maxMembers"), Map.entry("preview_cl_max_warps", "cla.maxWarps"),
                Map.entry("preview_cl_invite_duration", "cla.inviteDurationSeconds"), Map.entry("preview_cl_alliances", "cla.features.alliances"),
                Map.entry("preview_cl_friendly_pvp", "cla.features.friendlyPvp"), Map.entry("preview_cl_bank", "cla.features.bank"),
                Map.entry("preview_cl_ender_chest", "cla.features.clanEnderChest"), Map.entry("preview_cl_admin_create", "cla.features.adminOnlyCreate"),
                Map.entry("preview_cl_tag_min", "cla.tagMinLength"), Map.entry("preview_cl_tag_max", "cla.tagMaxLength"),
                Map.entry("preview_cl_name_min", "cla.nameMinLength"), Map.entry("preview_cl_name_max", "cla.nameMaxLength"),
                Map.entry("preview_cl_max_subowners", "cla.maxSubOwners"), Map.entry("preview_cl_description_max", "cla.descriptionMaxLength"),
                Map.entry("preview_cl_auto_delete_hours", "cla.autoDeleteOwnerOnly.hours"), Map.entry("preview_cl_auto_delete", "cla.autoDeleteOwnerOnly.enabled"),
                Map.entry("preview_cl_auto_delete_owner_only", "cla.autoDeleteOwnerOnly.enabled"),
                Map.entry("preview_cl_extra_warp", "cla.features.extraWarp"),
                Map.entry("preview_cl_role_management", "cla.features.roleManagement"), Map.entry("preview_cl_tag_color", "cla.placeholders.useClanColor"),
                Map.entry("preview_terrain_module", "modules.enabled.terreno"), Map.entry("preview_terrain_member_claims", "terrain.memberClaimsEnabled"),
                Map.entry("preview_terrain_member_chunks", "terrain.memberMaxChunks"), Map.entry("preview_terrain_vip_separate", "terrain.vipDifferentLimit"),
                Map.entry("preview_terrain_vip_chunks", "terrain.vipMaxChunks"), Map.entry("preview_terrain_admin_chunks", "terrain.adminMaxChunks"),
                Map.entry("preview_terrain_tool_cooldown", "toolRequestCooldowns.terrenoMillis"),
                Map.entry("preview_world_border_enabled", "borders.enabled"), Map.entry("preview_world_border_prevent_leaving", "borders.preventLeaving"),
                Map.entry("preview_overworld_border", "borders.overworld.size"), Map.entry("preview_nether_border", "borders.nether.size"),
                Map.entry("preview_end_border", "borders.end.size"), Map.entry("preview_lobby_return_on_join", "lobbySpawn.returnOnJoin"),
                Map.entry("preview_world_end_control", "endControl.enabled"), Map.entry("preview_world_end_protected", "endControl.protectedMode"),
                Map.entry("preview_world_end_portal_teleport", "endControl.teleportOnEndPortal"), Map.entry("preview_world_end_dragon_damage", "endControl.blockDragonDamage"),
                Map.entry("preview_world_end_destination_guard", "endControl.destinationGuard.enabled"), Map.entry("preview_world_end_guard_radius", "endControl.destinationGuard.radius"),
                Map.entry("preview_travel_rtp_module", "modules.enabled.rtp"), Map.entry("preview_travel_rtp_cooldown", "rtp.cooldownSeconds"),
                Map.entry("preview_travel_rtp_warmup", "rtp.warmupSeconds"), Map.entry("preview_travel_rtp_safety", "rtp.avoidWater"),
                Map.entry("preview_travel_rtp_nether", "rtp.npcNetherRadius"), Map.entry("preview_travel_tpa_module", "modules.enabled.tpa"),
                Map.entry("preview_travel_tpa_cooldown", "tpa.cooldownSeconds"),
                Map.entry("preview_travel_back_free_uses", "back.freeUses"), Map.entry("preview_travel_back_paid_uses", "back.paidUsesEnabled"),
                Map.entry("preview_travel_back_cost", "back.costPerUse"), Map.entry("preview_travel_back_death_location", "back.deathLocationMessageEnabled"),
                Map.entry("preview_shop_module", "modules.enabled.loja"), Map.entry("preview_shop_autosave", "shop.autosaveSeconds"),
                Map.entry("preview_vip_marketplace_enabled", "shop.vipMarketplace.enabled"), Map.entry("preview_shop_max_homes", "shop.vipMarketplace.maxHomesTotal"),
                Map.entry("preview_vip_kit_base_price", "shop.vipMarketplace.defaultKitPrice"), Map.entry("preview_shop_terrain_chunk_price", "shop.vipMarketplace.products.terrain_chunk.price"),
                Map.entry("preview_shop_terrain_pvp_price", "shop.vipMarketplace.products.terrain_pvp.price"), Map.entry("preview_shop_initial_terrain_chunks", "shop.vipMarketplace.initialTerrainChunks"),
                Map.entry("preview_shop_product_back", "shop.vipMarketplace.products.back.price"), Map.entry("preview_shop_product_home_slot", "shop.vipMarketplace.products.home_slot.price"),
                Map.entry("preview_shop_product_enderchest", "shop.vipMarketplace.products.enderchest.price"), Map.entry("preview_shop_product_craft", "shop.vipMarketplace.products.craft.price"),
                Map.entry("preview_shop_product_anvil", "shop.vipMarketplace.products.anvil.price"), Map.entry("preview_shop_product_top", "shop.vipMarketplace.products.top.price"),
                Map.entry("preview_shop_product_nickname", "shop.vipMarketplace.products.nickname.price"), Map.entry("preview_shop_product_auction_announce", "shop.vipMarketplace.products.auction_announce.price"),
                Map.entry("preview_ranks_module", "modules.enabled.vip_cargo"), Map.entry("preview_vip_kit_single_use", "vipKit.singleUsePerVip"),
                Map.entry("preview_vip_kit_cooldown", "vipKit.repeatCooldownSeconds"), Map.entry("preview_vip_kit_reset_on_set", "vipKit.resetUsageOnSetVip"),
                Map.entry("preview_key_timer_interval", "keysTimer.rewardIntervalSeconds"), Map.entry("preview_role_rewards_enabled", "cargoRewards.enabled"),
                Map.entry("preview_vip_announcement", "vipAnnouncement.enabled"), Map.entry("preview_vip_announcement_stay", "vipAnnouncement.stayTicks"),
                Map.entry("preview_vote_announcement", "communityVotes.announceInChat"),
                Map.entry("preview_hologram_module", "modules.enabled.holograma"), Map.entry("preview_hologram_render_distance", "holograma.renderDistanceChunks"),
                Map.entry("preview_hologram_background", "holograma.backgroundEnabled"), Map.entry("preview_hologram_line_width", "holograma.lineWidth"),
                Map.entry("preview_hologram_force_bold", "holograma.forceBold"),
                Map.entry("preview_npc_module", "modules.enabled.npc"), Map.entry("preview_npc_render_distance", "npc.renderDistanceChunks"),
                Map.entry("preview_npc_hologram_offset", "npc.hologramOffsetY"), Map.entry("preview_npc_model_hologram_gap", "npc.modelHologramGapY"),
                Map.entry("preview_npc_pack_required", "npc.modelResourcePackRequired"), Map.entry("preview_npc_geyser_bridge", "npc.geyserBridge.autoInstall"),
                Map.entry("preview_backup_enabled", "backup.enabled"), Map.entry("preview_backup_interval", "backup.intervalHours"),
                Map.entry("preview_backup_provider", "backup.provider"), Map.entry("preview_backup_local_retention", "backup.localRetention"),
                Map.entry("preview_backup_remote_retention", "backup.remoteRetentionDays"), Map.entry("preview_backup_include_worlds", "backup.include.worlds"),
                Map.entry("preview_backup_include_plugin_data", "backup.include.pluginData"),
                Map.entry("preview_idioma_global", "language"), Map.entry("preview_modo_manuten_o", "maintenance.enabled"),
                Map.entry("preview_a_o_da_manuten_o", "maintenance.mode"), Map.entry("preview_verificador_de_atualiza_o", "updateChecker.enabled"),
                Map.entry("preview_avisar_administradores_ao_entrar", "updateChecker.notifyAdminsOnJoin"),
                Map.entry("preview_canal_padr_o", "chat.defaultChannel"), Map.entry("preview_chat_local", "chat.local.enabled"),
                Map.entry("preview_raio_do_chat_local", "chat.local.radius"), Map.entry("preview_somente_na_mesma_dimens_o", "chat.local.sameWorldOnly"),
                Map.entry("preview_chat_global", "chat.global.enabled"), Map.entry("preview_bloquear_chat_global_para_membros", "chat.global.blockMembers"),
                Map.entry("preview_cooldown_do_chat_global", "chat.global.cooldownSeconds"), Map.entry("preview_receber_chat_vanilla_no_bedrock", "chat.bedrock.receiveVanillaChat"),
                Map.entry("preview_evento_mensagens_do_chat", "discordLink.events.chat"), Map.entry("preview_evento_entrada_e_sa_da", "discordLink.events.join"),
                Map.entry("preview_evento_conquistas_e_mortes", "discordLink.events.advancements"), Map.entry("preview_evento_in_cio_e_parada", "discordLink.events.serverStart"),
                Map.entry("preview_traduzir_embeds_para_pt_br", "discordLink.translateEmbedsToPtBr"),
                Map.entry("preview_limite_de_contas_por_ip", "multiAccount.enabled"), Map.entry("preview_contas_ilimitadas", "multiAccount.unlimitedAccounts"),
                Map.entry("preview_contas_por_ip", "multiAccount.maxAccountsPerIp"), Map.entry("preview_exigir_auraclient", "modGate.requireAuraClient"),
                Map.entry("preview_tempo_de_handshake", "modGate.handshakeTimeoutTicks"),
                Map.entry("preview_resource_pack_java", "javaResourcePack.enabled"), Map.entry("preview_pack_obrigat_rio_no_java", "javaResourcePack.required"),
                Map.entry("preview_reenviar_pack_a_cada_entrada", "javaResourcePack.sendEveryJoin"), Map.entry("preview_resource_pack_bedrock", "bedrockResourcePack.enabled"),
                Map.entry("preview_sha_1_do_pack_java", "javaResourcePack.sha1"), Map.entry("preview_sha_1_do_pack_bedrock", "bedrockResourcePack.sha1"),
                Map.entry("preview_npc_model_pack_sha", "npc.modelResourcePackSha1"),
                Map.entry("preview_url_da_extens_o_rel_quias", "extensionDownloads.reliquias.url"),
                Map.entry("preview_sha_256_da_extens_o_rel_quias", "extensionDownloads.reliquias.sha256"),
                Map.entry("preview_url_da_extens_o_dialogengine", "extensionDownloads.dialogengine.url"),
                Map.entry("preview_sha_256_da_extens_o_dialogengine", "extensionDownloads.dialogengine.sha256"),
                Map.entry("preview_loja_jogador", "modules.enabled.shop_chest"), Map.entry("preview_caixas", "modules.enabled.caixa"),
                Map.entry("preview_chaves_timer", "modules.enabled.keys_timer"), Map.entry("preview_lobby_spawn", "modules.enabled.lobby_spawn"));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void registerAdminInputListener() {
        try {
            Class<?> rawEventType = engineLoader.loadClass("ai.resourcepack.dialogs.api.event.DialogClickEvent");
            if (!Event.class.isAssignableFrom(rawEventType)) return;
            Class<? extends Event> eventType = (Class<? extends Event>) rawEventType;
            EventExecutor executor = (listener, event) -> applyAdminInput(event);
            Bukkit.getPluginManager().registerEvent(eventType, settingsListener, EventPriority.NORMAL,
                    executor, plugin, true);
        } catch (Throwable ex) {
            context.logger().warning("Nao foi possivel registrar os campos de texto do menu ADMIN: " + rootMessage(ex));
        }
    }

    private void applyAdminInput(Event event) {
        try {
            String dialogId = String.valueOf(event.getClass().getMethod("getDialogId").invoke(event));
            String buttonId = String.valueOf(event.getClass().getMethod("getButtonId").invoke(event));
            if (!(NAMESPACE + ":admin_input").equals(dialogId) || !"admin_apply".equals(buttonId)) return;
            Player player = (Player) event.getClass().getMethod("getPlayer").invoke(event);
            if (!isAdminViewer(player)) return;
            Map<?, ?> values = (Map<?, ?>) event.getClass().getMethod("getValues").invoke(event);
            Map<?, ?> inputs = (Map<?, ?>) event.getClass().getMethod("getInputs").invoke(event);
            String key = String.valueOf(values.get("admin_key"));
            String path = adminTextPath(key);
            Object submitted = inputs.get("admin_value");
            String value = submitted == null ? "" : String.valueOf(submitted).trim();
            if (path == null || !validAdminText(key, value)) {
                event.getClass().getMethod("setCancelled", boolean.class).invoke(event, true);
                player.sendMessage("§cValor inválido. Confira o formato e tente novamente.");
                return;
            }
            if (key.equals("preview_cargo_din_mico_selecionado")) {
                String selected = plugin.getCargoManager() == null ? "" : plugin.getCargoManager().resolveCargoKey(value);
                if (selected.isBlank()) throw new IllegalArgumentException("Escolha um cargo registrado.");
                selectedAdminCargo.put(player.getUniqueId(), selected);
            } else if (key.equals("preview_dynamic_vip_rank_glyph")) {
                String selected = selectedAdminCargo.getOrDefault(player.getUniqueId(), "");
                if (selected.isBlank() || plugin.getCargoManager() == null
                        || !plugin.getCargoManager().updateCustomCargo(selected, value)) {
                    throw new IllegalArgumentException("Selecione um cargo personalizado antes de editar o glyph.");
                }
            } else if (key.equals("preview_dynamic_cargo_key_id")) {
                String selected = selectedAdminCargo.getOrDefault(player.getUniqueId(), "");
                if (selected.isBlank()) throw new IllegalArgumentException("Selecione um cargo primeiro.");
                if (!value.isBlank() && (plugin.getCrateManager() == null
                        || com.rogih.kingdoms.managers.CrateManager.CrateType.parse(value) == null)) {
                    throw new IllegalArgumentException("Use o ID de uma caixa registrada, ou deixe vazio.");
                }
                plugin.getConfig().set("cargoRewards.roles." + selected + ".key", value);
                plugin.saveConfig();
            } else if (key.equals("preview_travel_rtp_radius")) {
                String[] parts = value.split(",", -1);
                if (parts.length != 2) throw new IllegalArgumentException("Use mínimo,máximo para o raio RTP.");
                int min = Integer.parseInt(parts[0].trim()), max = Integer.parseInt(parts[1].trim());
                if (min < 0 || max < min || max > 30_000_000) throw new IllegalArgumentException("Faixa de RTP inválida.");
                plugin.getConfig().set("rtp.minRadius", min);
                plugin.getConfig().set("rtp.maxRadius", max);
            } else if (key.equals("preview_travel_homes_limits")) {
                String[] parts = value.split(",", -1);
                if (parts.length != 2) throw new IllegalArgumentException("Use limite de membro,limite VIP.");
                int member = Integer.parseInt(parts[0].trim()), vip = Integer.parseInt(parts[1].trim());
                if (member < 0 || vip < member || vip > 10_000) throw new IllegalArgumentException("Limites de homes inválidos.");
                plugin.getConfig().set("homes.defaultLimit", member);
                plugin.getConfig().set("homes.vipLimit", vip);
            } else if (!path.startsWith("__")) {
                plugin.getConfig().set(path, value);
            }
            if (!key.equals("preview_dynamic_vip_rank_glyph")) plugin.saveConfig();
            applyAdminTextRuntimeEffect(key);
            player.sendMessage("§aConfiguração atualizada: §f" + adminTextLabel(key) + "§a.");
            event.getClass().getMethod("setCancelled", boolean.class).invoke(event, true);
            Object context = event.getClass().getMethod("getContext").invoke(event);
            String returnDialog = String.valueOf(values.get("admin_return_dialog"));
            if (returnDialog.startsWith(NAMESPACE + ":admin_menu_")) syncAdminSettings(player, returnDialog.substring((NAMESPACE + ":").length()));
            context.getClass().getMethod("back").invoke(context);
        } catch (Throwable ex) {
            context.logger().warning("Falha ao salvar campo do menu ADMIN: " + rootMessage(ex));
            try {
                event.getClass().getMethod("setCancelled", boolean.class).invoke(event, true);
                Player player = (Player) event.getClass().getMethod("getPlayer").invoke(event);
                if (player != null && player.isOnline()) {
                    String message = ex instanceof IllegalArgumentException && ex.getMessage() != null
                            ? ex.getMessage() : "Nao foi possivel salvar esta configuracao.";
                    player.sendMessage("§c" + message);
                }
            } catch (ReflectiveOperationException ignored) {
            }
        }
    }

    private String adminTextPath(String key) {
        return switch (key) {
            case "preview_backup_bucket" -> "backup.backblaze.bucketName";
            case "preview_backup_secret" -> "backup.backblaze.applicationKey";
            case "preview_backup_server_id" -> "backup.serverId";
            case "preview_backup_prefix" -> "backup.backblaze.prefix";
            case "preview_backup_bucket_id" -> "backup.backblaze.bucketId";
            case "preview_url_do_webhook" -> "discordLink.webhookUrl";
            case "preview_nome_do_webhook" -> "discordLink.webhookUsername";
            case "preview_avatar_do_webhook" -> "discordLink.webhookAvatarUrl";
            case "preview_npc_model_pack_url" -> "npc.modelResourcePackUrl";
            case "preview_url_do_pack_java" -> "javaResourcePack.url";
            case "preview_url_do_pack_bedrock" -> "bedrockResourcePack.url";
            case "preview_url_da_extens_o_rel_quias" -> "extensionDownloads.reliquias.url";
            case "preview_url_da_extens_o_dialogengine" -> "extensionDownloads.dialogengine.url";
            case "preview_sha_1_do_pack_java" -> "javaResourcePack.sha1";
            case "preview_sha_1_do_pack_bedrock" -> "bedrockResourcePack.sha1";
            case "preview_npc_model_pack_sha" -> "npc.modelResourcePackSha1";
            case "preview_sha_256_da_extens_o_rel_quias" -> "extensionDownloads.reliquias.sha256";
            case "preview_sha_256_da_extens_o_dialogengine" -> "extensionDownloads.dialogengine.sha256";
            case "preview_mensagem_de_bloqueio_por_ip" -> "multiAccount.kickMessage";
            case "preview_mensagem_de_recusa_auraclient" -> "modGate.kickMessage";
            case "preview_dimens_o_de_spawn" -> "spawn-world";
            case "preview_dimens_o_de_destino" -> "maintenance.destinationDimension";
            case "preview_travel_rtp_radius", "preview_travel_homes_limits" -> "__pair__";
            case "preview_cargo_din_mico_selecionado" -> "__cargo_select__";
            case "preview_dynamic_vip_rank_glyph" -> "__cargo_glyph__";
            case "preview_dynamic_cargo_key_id" -> "__cargo_key__";
            default -> null;
        };
    }

    private String adminTextLabel(String key) {
        return switch (key) {
            case "preview_backup_bucket" -> "Nome do bucket";
            case "preview_backup_secret" -> "Application Key do Backblaze";
            case "preview_backup_server_id" -> "ID do servidor de backup";
            case "preview_backup_prefix" -> "Prefixo do backup";
            case "preview_backup_bucket_id" -> "ID do bucket";
            case "preview_url_do_webhook" -> "URL do webhook";
            case "preview_nome_do_webhook" -> "Nome do webhook";
            case "preview_avatar_do_webhook" -> "Avatar do webhook";
            case "preview_npc_model_pack_url" -> "URL do pack dos NPCs";
            case "preview_url_do_pack_java" -> "URL do pack Java";
            case "preview_url_do_pack_bedrock" -> "URL do pack Bedrock";
            case "preview_url_da_extens_o_rel_quias" -> "URL da extensão Relíquias";
            case "preview_url_da_extens_o_dialogengine" -> "URL da extensão DialogEngine";
            case "preview_sha_1_do_pack_java" -> "SHA-1 do pack Java";
            case "preview_sha_1_do_pack_bedrock" -> "SHA-1 do pack Bedrock";
            case "preview_npc_model_pack_sha" -> "SHA-1 do pack NPC";
            case "preview_sha_256_da_extens_o_rel_quias" -> "SHA-256 da extensão Relíquias";
            case "preview_sha_256_da_extens_o_dialogengine" -> "SHA-256 da extensão DialogEngine";
            case "preview_mensagem_de_bloqueio_por_ip" -> "Mensagem de bloqueio por IP";
            case "preview_mensagem_de_recusa_auraclient" -> "Mensagem de recusa do AuraClient";
            case "preview_dimens_o_de_spawn" -> "Dimensão de spawn";
            case "preview_dimens_o_de_destino" -> "Destino da manutenção";
            case "preview_travel_rtp_radius" -> "Raio RTP (mínimo,máximo)";
            case "preview_travel_homes_limits" -> "Limites de homes (membro,VIP)";
            case "preview_cargo_din_mico_selecionado" -> "Cargo registrado";
            case "preview_dynamic_vip_rank_glyph" -> "Glyph do cargo selecionado";
            case "preview_dynamic_cargo_key_id" -> "ID da chave inicial do cargo";
            default -> "Configuração";
        };
    }

    private boolean validAdminText(String key, String value) {
        if (value.length() > 512 || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) return false;
        if (key.contains("url") || key.contains("avatar")) return value.isBlank() || value.startsWith("https://");
        if (key.contains("sha_1")) return value.isBlank() || value.matches("(?i)[0-9a-f]{40}");
        if (key.contains("sha_256")) return value.isBlank() || value.matches("(?i)[0-9a-f]{64}");
        if (key.equals("preview_travel_rtp_radius") || key.equals("preview_travel_homes_limits")) {
            if (!value.matches("[0-9 ]{1,8},[0-9 ]{1,8}")) return false;
            String[] parts = value.split(",", -1);
            try {
                int first = Integer.parseInt(parts[0].trim()), second = Integer.parseInt(parts[1].trim());
                return key.equals("preview_travel_rtp_radius")
                        ? first >= 0 && second >= first && second <= 30_000_000
                        : first >= 0 && second >= first && second <= 10_000;
            } catch (NumberFormatException ignored) { return false; }
        }
        if (key.equals("preview_backup_server_id")) return value.isBlank() || value.matches("[A-Za-z0-9_-]{1,64}");
        if (key.equals("preview_backup_secret")) return value.matches("[A-Za-z0-9_-]{1,256}");
        if (key.equals("preview_backup_bucket_id")) return value.isBlank() || value.matches("[A-Za-z0-9-]{1,128}");
        if (key.equals("preview_cargo_din_mico_selecionado")) return value.matches("[A-Za-z0-9_-]{1,48}");
        if (key.equals("preview_dynamic_cargo_key_id")) return value.isBlank() || value.matches("[A-Za-z0-9_-]{1,32}");
        if (key.equals("preview_dynamic_vip_rank_glyph")) return !value.isBlank() && value.length() <= 64;
        return true;
    }

    private void applyAdminTextRuntimeEffect(String key) {
        if (key.startsWith("preview_backup_") && plugin.getBackupManager() != null) {
            plugin.getBackupManager().startSchedule();
        } else if (key.equals("preview_dimens_o_de_spawn") && plugin.getWorldSpawnListener() != null) {
            plugin.getWorldSpawnListener().syncRespawnWorld();
        }
    }

    private String moduleKeyForSetting(String setting) {
        return switch (setting) {
            case "preview_discord" -> "discord"; case "preview_chat" -> "chat";
            case "preview_login" -> "login"; case "preview_loja" -> "loja";
            case "preview_miss_es" -> "missao"; case "preview_terreno" -> "terreno";
            case "preview_prote_o" -> "protecao"; case "preview_npcs" -> "npc";
            case "preview_hologramas" -> "holograma"; case "preview_tpa" -> "tpa";
            case "preview_back" -> "back"; case "preview_skin" -> "skin";
            case "preview_alterar_nick" -> "mudarnick"; case "preview_limpeza_de_itens" -> "clearlag";
            case "preview_coleta_autom_tica" -> "autopickup"; case "preview_world_border" -> "border";
            case "preview_itens_bloqueados" -> "blocked_items"; case "preview_combat_log" -> "combatlog";
            case "preview_duelo" -> "duelo"; case "preview_estado_de_pvp" -> "pvp_state";
            case "preview_cl" -> "cla"; case "preview_cargos_vip" -> "vip_cargo";
            case "preview_warps" -> "warp"; case "preview_rtp" -> "rtp";
            case "preview_homes" -> "sethome"; case "preview_kits" -> "kit";
            case "preview_regras" -> "regras"; case "preview_ajuda" -> "ajuda";
            case "preview_saldo_e_pagamentos" -> "saldo_pix"; case "preview_ferramenta_de_admin" -> "graveto";
            case "preview_vanish" -> "vanish"; case "preview_bedrock_ui_backend" -> "bedrockuibackend";
            case "preview_loja_jogador" -> "shop_chest"; case "preview_caixas" -> "caixa";
            case "preview_chaves_timer" -> "keys_timer"; case "preview_lobby_spawn" -> "lobby_spawn";
            case "preview_terrain_module" -> "terreno"; case "preview_cl_module" -> "cla";
            case "preview_shop_module" -> "loja"; case "preview_npc_module" -> "npc";
            case "preview_hologram_module" -> "holograma"; case "preview_travel_rtp_module" -> "rtp";
            case "preview_travel_tpa_module" -> "tpa";
            default -> null;
        };
    }

    private void refreshWorldPage(Object clickContext, Player player, int page) throws ReflectiveOperationException {
        List<WorldInfo> worlds = worldRows();
        int pageCount = Math.max(1, (worlds.size() + 5) / 6);
        int safePage = Math.floorMod(page, pageCount);
        Map<String, String> values = pageValues(player, worlds, safePage, pageCount);
        Class<?> clickContextType = engineLoader.loadClass("ai.resourcepack.dialogs.api.ClickContext");
        Method set = clickContextType.getMethod("set", String.class, String.class);
        for (Map.Entry<String, String> entry : values.entrySet()) {
            set.invoke(clickContext, entry.getKey(), entry.getValue());
        }
        clickContextType.getMethod("refresh").invoke(clickContext);
    }

    private List<WorldInfo> worldRows() {
        WorldManager manager = plugin.getWorldManager();
        if (manager == null) return List.of();
        List<String> names = manager.listKnownWorldNames();
        List<WorldInfo> discovered = new ArrayList<>(names.size());
        for (String name : names) {
            World world = Bukkit.getWorld(name);
            World.Environment environment = world != null ? world.getEnvironment() : environment(manager.getMeta(name));
            String dimensionKey = dimensionKey(world, name, environment);
            discovered.add(new WorldInfo(name, displayName(name, environment), dimensionKey, environment,
                    world == null ? 0 : world.getPlayers().size(), world != null, true));
        }
        Set<String> used = new HashSet<>();
        List<WorldInfo> rows = new ArrayList<>(5);
        rows.add(standardWorld(discovered, used, "Lobby", "minecraft:lobby", "lobby", World.Environment.NORMAL,
                info -> info.name.equalsIgnoreCase("lobby")));
        GuiMenuManager menus = plugin.getGuiMenuManager();
        String survivalTarget = menus == null ? "world" : menus.worldTarget("survival");
        rows.add(configuredWorld(discovered, used, "Survival", "minecraft:overworld", World.Environment.NORMAL,
                survivalTarget));
        rows.add(standardWorld(discovered, used, "Nether", "minecraft:the_nether", "world_nether", World.Environment.NETHER,
                info -> info.name.toLowerCase(Locale.ROOT).contains("nether")));
        rows.add(standardWorld(discovered, used, "The End", "minecraft:the_end", "world_the_end", World.Environment.THE_END,
                info -> info.name.toLowerCase(Locale.ROOT).contains("end")));
        WorldProfileManager profiles = plugin.getWorldProfileManager();
        WorldProfileManager.WorldProfile profile = profiles == null
                ? null : profiles.get("bedwarsandminigames");
        String profileEntry = profile == null ? "" : profile.entryWorld();
        rows.add(profileWorld(manager, used, "Minigames", "minecraft:minigames", profileEntry));
        return rows;
    }

    private WorldInfo profileWorld(WorldManager manager, Set<String> used, String label,
                                   String dimensionKey, String worldName) {
        if (worldName == null || worldName.isBlank()) {
            return new WorldInfo("", label, dimensionKey, World.Environment.NORMAL, 0, false, false);
        }
        String normalizedName = worldName.toLowerCase(Locale.ROOT);
        if (used.contains(normalizedName)) {
            return new WorldInfo("", label, dimensionKey, World.Environment.NORMAL, 0, false, false);
        }
        World world = Bukkit.getWorld(worldName);
        boolean exists = world != null || manager.resolveWorldFolder(worldName) != null;
        if (!exists) {
            return new WorldInfo("", label, dimensionKey, World.Environment.NORMAL, 0, false, false);
        }
        used.add(normalizedName);
        World.Environment environment = world == null ? World.Environment.NORMAL : world.getEnvironment();
        return new WorldInfo(world == null ? worldName : world.getName(), label,
                dimensionKey(world, worldName, environment), environment,
                world == null ? 0 : world.getPlayers().size(), world != null, true);
    }

    private WorldInfo configuredWorld(List<WorldInfo> worlds, Set<String> used, String label, String dimensionKey,
                                      World.Environment environment, String targetName) {
        WorldInfo match = targetName == null || targetName.isBlank() ? null
                : worlds.stream().filter(info -> info.id.equalsIgnoreCase(targetName)).findFirst().orElse(null);
        if (match == null || used.contains(match.id.toLowerCase(Locale.ROOT))) {
            return new WorldInfo("", label, dimensionKey, environment, 0, false, false);
        }
        used.add(match.id.toLowerCase(Locale.ROOT));
        return new WorldInfo(match.id, label, match.dimensionKey, match.environment,
                match.players, match.loaded, true);
    }

    private WorldInfo standardWorld(List<WorldInfo> worlds, Set<String> used, String label, String dimensionKey,
                                    String fallback, World.Environment environment,
                                    java.util.function.Predicate<WorldInfo> nameMatch) {
        // Resolve canonical world folder names first. Some server APIs expose an
        // ambiguous/default dimension key for custom worlds, which could otherwise
        // make Lobby consume the Survival world (or the same world be selected twice).
        WorldInfo match = null;
        if (!fallback.isBlank()) {
            match = worlds.stream().filter(info -> !used.contains(info.id.toLowerCase(Locale.ROOT)))
                    .filter(info -> info.id.equalsIgnoreCase(fallback)).findFirst().orElse(null);
        }
        if (match == null) match = worlds.stream().filter(info -> !used.contains(info.id.toLowerCase(Locale.ROOT)))
                .filter(info -> info.environment == environment && nameMatch.test(info)).findFirst().orElse(null);
        if (match == null) match = worlds.stream().filter(info -> !used.contains(info.id.toLowerCase(Locale.ROOT)))
                .filter(info -> info.dimensionKey.equalsIgnoreCase(dimensionKey)).findFirst().orElse(null);
        if (match == null && environment != World.Environment.NORMAL) {
            match = worlds.stream().filter(info -> !used.contains(info.id.toLowerCase(Locale.ROOT)))
                    .filter(info -> info.environment == environment).findFirst().orElse(null);
        }
        if (match != null) {
            used.add(match.id.toLowerCase(Locale.ROOT));
            return new WorldInfo(match.id, label, match.dimensionKey, match.environment,
                    match.players, match.loaded, true);
        }
        // Keep the standard card in place, but give it no target so its action stays blocked.
        return new WorldInfo("", label, dimensionKey, environment, 0, false, false);
    }

    private static String dimensionKey(World world, String worldName, World.Environment environment) {
        if (world != null) {
            try {
                Object key = World.class.getMethod("getKey").invoke(world);
                if (key != null && !key.toString().isBlank()) return key.toString();
            } catch (ReflectiveOperationException ignored) { }
        }
        String normalized = worldName == null ? "" : worldName.toLowerCase(Locale.ROOT);
        if (normalized.equals("lobby")) return "minecraft:lobby";
        if (normalized.equals("world") || normalized.equals("overworld")) return "minecraft:overworld";
        if (normalized.equals("world_nether") || normalized.equals("the_nether") || normalized.equals("nether")) {
            return "minecraft:the_nether";
        }
        if (normalized.equals("world_the_end") || normalized.equals("the_end") || normalized.equals("end")) {
            return "minecraft:the_end";
        }
        return switch (environment) {
            case NETHER -> "minecraft:the_nether";
            case THE_END -> "minecraft:the_end";
            default -> "unknown:" + normalized;
        };
    }

    private Map<String, String> pageValues(Player player, List<WorldInfo> worlds, int page, int pages) {
        Map<String, String> values = new LinkedHashMap<>();
        boolean pt = isPortuguese(player);
        int maxPlayers = maxPlayersPerWorld();
        boolean restarting = plugin.getMaintenanceManager() != null && plugin.getMaintenanceManager().isEnabled();
        put(values, "world_title", pt ? "Dimensões do servidor" : "Server Dimensions");
        put(values, "world_heading", pt ? "Dimensões" : "Dimensions");
        put(values, "world_choose", pt ? "Escolha uma dimensão" : "Choose a dimension");
        put(values, "world_next_tooltip", pt ? "Próxima página\nVer outras dimensões.\n\nClique para avançar."
                : "Next page\nView other dimensions.\n\nClick to continue.");
        put(values, "world_next_tooltip_title", pt ? "Próxima página" : "Next page");
        put(values, "world_next_tooltip_body", pt ? "Ver outras dimensões." : "View other dimensions.");
        put(values, "world_next_tooltip_action", pt ? "Clique para avançar." : "Click to continue.");
        put(values, "world_page_label", (pt ? "Página " : "Page ") + (page + 1)
                + (pt ? " de " : " of ") + pages);
        put(values, "world_close", pt ? "Fechar" : "Close");
        put(values, "world_page", Integer.toString(page + 1));
        put(values, "world_pages", Integer.toString(pages));
        for (int slot = 0; slot < 6; slot++) {
            int index = page * 6 + slot;
            String prefix = "world_" + (slot + 1) + "_";
            if (index >= worlds.size()) {
                put(values, prefix + "id", "");
                put(values, prefix + "name", "");
                put(values, prefix + "environment", "");
                put(values, prefix + "icon", "");
                put(values, prefix + "players", "0");
                put(values, prefix + "count", "");
                put(values, prefix + "button", "");
                put(values, prefix + "tooltip", "");
                continue;
            }

            WorldInfo info = worlds.get(index);
            boolean blocked = !info.exists || (info.environment == World.Environment.NETHER && plugin.isNetherAccessBlocked())
                    || (info.environment == World.Environment.THE_END && plugin.isEndAccessBlocked());
            String state = restarting ? (pt ? "Reiniciando" : "Restarting")
                    : info.loaded ? (pt ? "Online" : "Online") : (pt ? "Offline" : "Offline");
            String access = !info.exists ? (pt ? "Indisponível" : "Unavailable")
                    : blocked ? (pt ? "Bloqueado" : "Blocked") : "";
            put(values, prefix + "id", info.id);
            put(values, prefix + "name", info.name);
            put(values, prefix + "environment", state);
            put(values, prefix + "icon", "");
            put(values, prefix + "players", Integer.toString(info.players));
            put(values, prefix + "count", info.players + " / " + maxPlayers);
            put(values, prefix + "button", blocked ? access : (pt ? "Entrar" : "Join"));
            String env = environmentLabel(info.environment, pt);
            put(values, prefix + "tooltip", info.name + "\n" + env + " · " + state
                    + (blocked ? " · " + access : "")
                    + "\n" + (pt ? "Jogadores" : "Players") + ": " + info.players + " / " + maxPlayers
                    + "\n\n" + (blocked ? (pt ? "Acesso desativado pelo servidor" : "Access disabled by the server")
                    : (pt ? "Clique para entrar" : "Click to enter")));
        }
        return Map.copyOf(values);
    }

    private int maxPlayersPerWorld() {
        return Math.max(1, context.config().getInt("aura.worlds.playerCountMax",
                context.config().getInt("worlds.playerCountMax", 500)));
    }

    private void put(Map<String, String> values, String key, String value) {
        String safe = value == null ? "" : value.replace('\r', ' ');
        try {
            if (api != null) safe = String.valueOf(engineLoader.loadClass("ai.resourcepack.dialogs.api.DialogEngineAPI")
                    .getMethod("escape", String.class).invoke(api, safe));
        } catch (ReflectiveOperationException ignored) { }
        values.put(key, safe);
    }

    private static int parsePage(Object value) {
        try { return Math.max(0, Integer.parseInt(String.valueOf(value)) - 1); }
        catch (RuntimeException ignored) { return 0; }
    }

    private static boolean isPortuguese(Player player) {
        String locale = player.locale().toString().toLowerCase(Locale.ROOT);
        return locale.startsWith("pt");
    }

    private static World.Environment environmentOf(WorldManager manager, String name) {
        World world = Bukkit.getWorld(name);
        return world != null ? world.getEnvironment() : environment(manager.getMeta(name));
    }

    private boolean teleport(Player player, String worldName) {
        if (player == null || !player.isOnline()) return false;
        if (worldName == null || worldName.isBlank()) return false;
        WorldManager manager = plugin.getWorldManager();
        WorldProfileManager profiles = plugin.getWorldProfileManager();
        WorldProfileManager.WorldProfile targetProfile = profiles == null
                ? null : profiles.getForWorld(worldName);
        boolean registeredProfileEntry = targetProfile != null
                && worldName.equalsIgnoreCase(targetProfile.entryWorld());
        if (manager == null || (!registeredProfileEntry
                && manager.listKnownWorldNames().stream().noneMatch(n -> n.equalsIgnoreCase(worldName)))) {
            player.sendMessage("§cEssa dimensão não está mais disponível.");
            return false;
        }
        World world = Bukkit.getWorld(worldName);
        World.Environment env = world != null ? world.getEnvironment() : environment(manager.getMeta(worldName));
        if (env == World.Environment.NETHER && plugin.isNetherAccessBlocked()) {
            player.sendMessage(plugin.tr("endportal.nether_blocked"));
            return false;
        }
        if (env == World.Environment.THE_END && plugin.isEndAccessBlocked()) {
            player.sendMessage(plugin.tr("endportal.end_blocked"));
            return false;
        }
        GuiMenuManager menus = plugin.getGuiMenuManager();
        if (menus != null && worldName.equalsIgnoreCase(menus.worldTarget("survival"))) {
            if (profiles != null && profiles.getForWorld(player.getWorld().getName()) != null
                    && profiles.returnToPreviousLocation(player, manager)) {
                return true;
            }
            return menus.teleportToSurvival(player, worldName);
        }
        if (registeredProfileEntry && profiles != null && targetProfile != null) {
            return profiles.enterProfile(player, targetProfile.id(), manager);
        }
        WorldManager.TeleportResult result = manager.teleportToWorld(player, worldName);
        if (result == WorldManager.TeleportResult.FOLDER_NOT_FOUND || result == WorldManager.TeleportResult.LOAD_FAILED) {
            player.sendMessage("§cNão foi possível carregar essa dimensão.");
            return false;
        }
        return true;
    }

    private boolean isAdminViewer(Player player) {
        return player != null && (player.isOp() || player.hasPermission("kingdoms.admin")
                || player.getScoreboardTags().contains("OP"));
    }

    private boolean registerDialogPack() throws ReflectiveOperationException {
        JavaResourcePackManager packs = plugin.getJavaResourcePackManager();
        if (packs == null) {
            context.logger().warning("Gerenciador de packs do Aura indisponivel; nao foi possivel integrar o pack do DialogEngine ao lote pre-login.");
            return false;
        }
        drawnPack = api.getClass().getField("drawnPack").get(api);
        drawnPackPresent = drawnPack.getClass().getMethod("present");
        drawnPackUrl = drawnPack.getClass().getMethod("url");
        drawnPackUpload = drawnPack.getClass().getDeclaredMethod("upload");
        drawnPackUpload.setAccessible(true);
        drawnPackServe = drawnPack.getClass().getDeclaredMethod("serve");
        drawnPackServe.setAccessible(true);
        drawnPackSha1 = drawnPack.getClass().getDeclaredField("sha1");
        drawnPackSha1.setAccessible(true);
        drawnPackHosted = drawnPack.getClass().getDeclaredField("hosted");
        drawnPackHosted.setAccessible(true);
        drawnPackFailed = drawnPack.getClass().getDeclaredField("failed");
        drawnPackFailed.setAccessible(true);
        var idField = drawnPack.getClass().getDeclaredField("PACK_ID");
        idField.setAccessible(true);
        drawnPackId = (UUID) idField.get(null);
        cachedDialogPack = null;
        packs.registerAdditionalPack("dialogengine", () -> cachedDialogPack);
        if (packRefreshTask != null) packRefreshTask.cancel();
        packRefreshTask = Bukkit.getScheduler().runTaskTimer(plugin, this::refreshDialogPackCache, 1L, 20L);
        context.logger().info("Resource pack desenhado do DialogEngine registrado no lote pre-login do Aura.");
        return true;
    }

    private void refreshDialogPackCache() {
        try {
            if (drawnPack == null || !Boolean.TRUE.equals(drawnPackPresent.invoke(drawnPack))) return;
            String hash = String.valueOf(drawnPackSha1.get(drawnPack));
            if (!hash.matches("(?i)[0-9a-f]{40}")) return;

            // Do not replace a published URL with DrawnPack's local fallback URL
            // on each refresh after pack.send has been restored to false.
            if (cachedDialogPack != null) {
                if (hash.equalsIgnoreCase(cachedDialogPack.sha1())) return;
                cachedDialogPack = null;
            }

            String configuredUrl = context.config().getString("pack.url", "").trim();
            String hostMode = context.config().getString("pack.host", "upload").trim();
            String packUrl;
            if (!configuredUrl.isBlank()) {
                packUrl = configuredUrl;
            } else if (hostMode.equalsIgnoreCase("serve")) {
                drawnPackServe.invoke(drawnPack);
                packUrl = String.valueOf(drawnPackUrl.invoke(drawnPack));
            } else {
                String hosted = String.valueOf(drawnPackHosted.get(drawnPack));
                if (!hash.equalsIgnoreCase(hosted)) {
                    String failed = String.valueOf(drawnPackFailed.get(drawnPack));
                    if (hash.equalsIgnoreCase(failed)) {
                        if (!hash.equals(fallbackServedHash)) {
                            drawnPackServe.invoke(drawnPack);
                            fallbackServedHash = hash;
                        }
                        packUrl = String.valueOf(drawnPackUrl.invoke(drawnPack));
                    } else {
                        // DialogEngine gates its uploader on pack.send. Invoke the
                        // uploader directly once per pack hash so its independent
                        // join sender can remain disabled and retries do not flood it.
                        if (!hash.equals(uploadRequestedHash)) {
                            uploadRequestedHash = hash;
                            drawnPackUpload.invoke(drawnPack);
                        }
                        logPackState("uploading:" + hash,
                                "Enviando o pack do DialogEngine para hospedagem; ele entrara no proximo lote pre-login quando terminar.");
                        return;
                    }
                } else {
                    uploadRequestedHash = "";
                    fallbackServedHash = "";
                    // url() selects the hosted URL only while DialogEngine's
                    // upload mode is enabled. Toggle only while reading it.
                    boolean send = context.config().getBoolean("pack.send", false);
                    if (!send) context.config().set("pack.send", true);
                    try {
                        packUrl = String.valueOf(drawnPackUrl.invoke(drawnPack));
                    } finally {
                        if (!send) context.config().set("pack.send", false);
                    }
                }
            }
            if (packUrl.isBlank() || isLoopbackPackUrl(packUrl)) {
                cachedDialogPack = null;
                logPackState("unreachable:" + hash,
                        "Pack do DialogEngine nao foi incluido: a URL ainda aponta para localhost. Configure pack.url publico ou pack.public-host e libere a porta configurada.");
                return;
            }
            JavaResourcePackManager.AdditionalPack next =
                    new JavaResourcePackManager.AdditionalPack(drawnPackId, packUrl, hash, false);
            if (!next.equals(cachedDialogPack)) {
                cachedDialogPack = next;
                if (context.config().getBoolean("pack.send", false)) {
                    context.config().set("pack.send", false);
                    context.saveConfig();
                }
                logPackState("ready:" + hash, "Pack do DialogEngine publicado e pronto para o próximo lote pre-login do Aura.");
            }
        } catch (Throwable error) {
            context.logger().fine("Pack desenhado do DialogEngine ainda está sendo preparado: " + rootMessage(error));
        }
    }

    private void logPackState(String key, String message) {
        if (key.equals(lastPackState)) return;
        lastPackState = key;
        context.logger().info(message);
    }

    private static boolean isLoopbackPackUrl(String rawUrl) {
        try {
            String host = java.net.URI.create(rawUrl).getHost();
            if (host == null) return true;
            host = host.replace("[", "").replace("]", "");
            return host.equalsIgnoreCase("localhost") || host.equals("127.0.0.1")
                    || host.equals("0.0.0.0") || host.equals("::1");
        } catch (IllegalArgumentException ignored) {
            return true;
        }
    }

    private Object invokeApi(String name, Class<?>[] signature, Object... args) throws ReflectiveOperationException {
        Class<?> contract = engineLoader.loadClass("ai.resourcepack.dialogs.api.DialogEngineAPI");
        Method method = contract.getMethod(name, signature);
        return method.invoke(api, args);
    }

    private InputStream resource(String name) throws IOException {
        InputStream input = getClass().getClassLoader().getResourceAsStream(name);
        if (input == null) throw new IOException("recurso ausente no JAR do DialogEngine: " + name);
        return input;
    }

    private static World.Environment environment(WorldManager.WorldMeta meta) {
        if (meta == null || meta.environment == null) return World.Environment.NORMAL;
        try { return World.Environment.valueOf(meta.environment.toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException ignored) { return World.Environment.NORMAL; }
    }

    private static String displayName(String name, World.Environment environment) {
        if (name.equalsIgnoreCase("world") && environment == World.Environment.NORMAL) return "Overworld";
        if (name.equalsIgnoreCase("world_nether") || name.equalsIgnoreCase("the_nether")) return "Nether";
        if (name.equalsIgnoreCase("world_the_end") || name.equalsIgnoreCase("the_end")) return "The End";
        return name;
    }

    private static String environmentLabel(World.Environment environment, boolean pt) {
        return switch (environment) {
            case NETHER -> pt ? "Nether" : "Nether";
            case THE_END -> pt ? "O Fim" : "The End";
            default -> pt ? "Overworld" : "Overworld";
        };
    }

    private record WorldInfo(String id, String name, String dimensionKey, World.Environment environment, int players, boolean loaded,
                             boolean exists) { }

    private static Object objectMethod(Object proxy, Method method, Object[] args) {
        return switch (method.getName()) {
            case "toString" -> "Aura DialogEngine callback";
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == (args == null ? null : args[0]);
            default -> null;
        };
    }

    private static String rootMessage(Throwable throwable) {
        Throwable root = throwable;
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        return Optional.ofNullable(root.getMessage()).orElse(root.getClass().getSimpleName());
    }
}
