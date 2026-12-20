package ai.resourcepack.dialogs.aura;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Every action the Aura dialogs reference must have a provider:
 * a [dialogengine:*] tag the integration registers, a literal op
 * the Lite bridge dispatches, or a placeholder the bridge fills
 * with a dispatched op. A card with no dispatch shipped once
 * because nothing checked this; a click must also be answered
 * through the click context (open/refresh/close/stop), never left
 * for the redraw to bury.
 */
class DialogDispatchContractTest {

    /** Ops the Lite DialogBridge dispatches (mirror of its OPS). */
    private static final Set<String> OPS = Set.of(
            "close", "noop", "unavailable", "module", "back", "page",
            "shop", "homes", "warps", "missions", "rules", "tpa",
            "shopcat", "product", "quantity", "buy-selected",
            "sell-selected", "buy", "sell", "home", "warp",
            "missioncat", "mission", "activate", "cancel_mission",
            "creditshop", "world", "worldpage", "refresh",
            "admin_tab", "admin_edit", "admin_apply", "admin_setting");

    private static final Pattern ACTION =
            Pattern.compile("\\[dialogengine:([a-z_]+)]\\s*([^\"'\\]]*)");

    private static String integration() throws Exception {
        return Files.readString(Path.of(
                "src/main/java/ai/resourcepack/dialogs/aura/"
                        + "DialogEngineIntegration.java"));
    }

    @Test
    void everyDialogActionHasDispatch() throws Exception {
        String integration = integration();
        Set<String> tags = new TreeSet<>();
        Set<String> literalOps = new TreeSet<>();
        int dialogs = 0;
        try (Stream<Path> walk = Files.walk(
                Path.of("src/main/resources/drawn/aura_dialogengine"))) {
            for (Path file : walk.filter(p -> p.getFileName()
                    .toString().equals("dialog.yml")).toList()) {
                dialogs++;
                Matcher m = ACTION.matcher(Files.readString(file));
                while (m.find()) {
                    tags.add(m.group(1));
                    String arg = m.group(2).trim();
                    if (m.group(1).equals("player")
                            && !arg.startsWith("{") && !arg.isEmpty())
                        literalOps.add(arg.split("\\s+")[0]);
                }
            }
        }
        // 12 player/worlds dialogs; the drawn admin menu and the
        // YAML admin_input were removed (owner decision
        // 2026-12-20) and admin lands on the Lite admin menu.
        assertEquals(12, dialogs, "drawn dialogs");
        assertFalse(Files.exists(Path.of(
                "src/main/resources/dialogs/aura_dialogengine/"
                        + "admin_input.yml")));
        assertTrue(integration.contains(
                "context.openMenu(player, \"admin\")"),
                "admin pelo dialog cai no menu admin do Lite");
        for (String tag : tags)
            assertTrue(integration.contains(
                    "\"dialogengine:" + tag + "\""),
                    "tag sem provider: dialogengine:" + tag);
        for (String op : literalOps)
            assertTrue(OPS.contains(op),
                    "op literal sem dispatch no Lite: " + op);
        // The six main-menu cards are placeholder actions the
        // bridge fills (shop/homes/warps/missions/rules/tpa).
        String main = Files.readString(Path.of(
                "src/main/resources/drawn/aura_dialogengine/"
                        + "player_main/dialog.yml"));
        for (int i = 1; i <= 6; i++)
            assertTrue(main.contains(
                    "[dialogengine:player] {player_" + i + "_action}"),
                    "card " + i + " sem action");
    }

    @Test
    void clicksAreAnsweredThroughTheClickContext() throws Exception {
        String integration = integration();
        for (String answer : new String[]{"click.close()",
                "click.open(", "click.refresh()", "click.stop()"})
            assertTrue(integration.contains(answer), answer);
    }

    @Test
    void dialogTexturesRideTheMainPackOnly() throws Exception {
        // One download cycle: the drawn pack is not sent separately
        // (its assets are merged into the main Java bundle), so
        // opening a dialog sends no second pack.
        String config = Files.readString(
                Path.of("src/main/resources/config.yml"));
        assertTrue(config.contains("\n  send: false"),
                "pack.send deve nascer false");
        String extension = Files.readString(Path.of(
                "src/main/java/ai/resourcepack/dialogs/aura/"
                        + "DialogEngineExtension.java"));
        assertTrue(extension.contains("config.set(\"pack.send\", false)"),
                "migracao desliga o pack separado em config existente");
        assertFalse(integration().contains("sendResourcePack"));
        assertFalse(integration().contains("addResourcePack"));
    }

    @Test
    void drawnManifestListsExactlyTheShippedFiles() throws Exception {
        // files.txt is the install manifest: a listed file missing
        // from the jar warns at boot (the .backup ghosts), and an
        // unlisted file never installs. No admin, no backup.
        Path root = Path.of(
                "src/main/resources/drawn/aura_dialogengine");
        java.util.List<String> listed = Files.readAllLines(
                root.resolve("files.txt")).stream()
                .map(String::trim).filter(s -> !s.isEmpty()).toList();
        java.util.List<String> actual;
        try (Stream<Path> walk = Files.walk(root)) {
            actual = walk.filter(Files::isRegularFile)
                    .map(p -> root.relativize(p).toString()
                            .replace('\\', '/'))
                    .filter(s -> !s.endsWith("files.txt"))
                    .sorted().toList();
        }
        assertEquals(actual, listed.stream().sorted().toList());
        for (String file : listed) {
            assertFalse(file.startsWith("admin_menu_"), file);
            assertFalse(file.contains(".backup"), file);
        }
    }
}
