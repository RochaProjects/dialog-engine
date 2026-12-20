package ai.resourcepack.dialogs.core.drawn;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Shipped drawn dialogs must load with Studio down: every real
 * dialog in the jar carries its precompiled drawing, an update
 * never deletes a drawing the jar does not replace, and a fixed
 * jar with the same version still reinstalls.
 */
class DrawnInstallTest {

    @TempDir Path temp;

    private static String sha256(String text) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(text.replace("\r\n", "\n").getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void everyShippedDialogCarriesItsDrawing() throws Exception {
        Path root = Path.of("src/main/resources/drawn/aura_dialogengine");
        String listed = Files.readString(root.resolve("files.txt"));
        int dialogs = 0;
        try (var dirs = Files.list(root)) {
            for (Path dir : dirs.filter(Files::isDirectory).toList()) {
                dialogs++;
                assertTrue(Files.isRegularFile(dir.resolve("dialogs.json")),
                        dir.getFileName() + " has no precompiled dialogs.json");
                assertTrue(Files.isDirectory(dir.resolve("pack")),
                        dir.getFileName() + " has no pack");
                assertEquals(sha256(Files.readString(dir.resolve("dialog.yml"))),
                        Files.readString(dir.resolve(".built")).trim(),
                        dir.getFileName() + " .built does not match dialog.yml (stale redraw at boot)");
                assertTrue(listed.contains(dir.getFileName() + "/dialogs.json"),
                        dir.getFileName() + " drawing not in files.txt");
                assertTrue(listed.contains(dir.getFileName() + "/.built"),
                        dir.getFileName() + " .built not in files.txt");
            }
        }
        assertEquals(12, dialogs);
    }

    private ClassLoader resources(Map<String, String> files) {
        return new ClassLoader(null) {
            @Override public InputStream getResourceAsStream(String name) {
                String content = files.get(name);
                return content == null ? null
                        : new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8));
            }
        };
    }

    @Test
    void sameVersionNewContentReinstallsAndKeepsDrawing() throws Exception {
        Path into = temp.resolve("aura_dialogengine");
        Logger logger = Logger.getLogger("test");
        Map<String, String> v1 = Map.of(
                "drawn/aura_dialogengine/files.txt", "player_main/dialog.yml\n",
                "drawn/aura_dialogengine/player_main/dialog.yml", "title: A\n");
        assertTrue(DrawnInstall.install("Aura DialogEngine", "1.0.0",
                resources(v1), logger, "aura_dialogengine", into));
        // Drawing generated on the server (Studio redraw).
        Path dir = into.resolve("player_main");
        Files.writeString(dir.resolve("dialogs.json"), "[]");
        Files.writeString(dir.resolve(".built"), "abc");
        Files.createDirectories(dir.resolve("pack"));
        Files.writeString(dir.resolve("pack/pack.mcmeta"), "{}");

        // Same version, same content: nothing.
        assertFalse(DrawnInstall.install("Aura DialogEngine", "1.0.0",
                resources(v1), logger, "aura_dialogengine", into));

        // Same version, new source, still no drawing in the jar:
        // reinstalls the source and keeps the server's drawing.
        Map<String, String> v2src = Map.of(
                "drawn/aura_dialogengine/files.txt", "player_main/dialog.yml\nplayer_main/extra.txt\n",
                "drawn/aura_dialogengine/player_main/dialog.yml", "title: B\n",
                "drawn/aura_dialogengine/player_main/extra.txt", "x");
        assertTrue(DrawnInstall.install("Aura DialogEngine", "1.0.0",
                resources(v2src), logger, "aura_dialogengine", into));
        assertEquals("title: B\n", Files.readString(dir.resolve("dialog.yml")));
        assertEquals("[]", Files.readString(dir.resolve("dialogs.json")),
                "update deleted the only drawing");
        assertTrue(Files.isRegularFile(dir.resolve("pack/pack.mcmeta")));
    }
}
