package ai.resourcepack.dialogs.aura;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuraExtensionDescriptorTest {
    @Test
    void descriptorLoadsThroughAuraExtensionManager() throws IOException {
        Properties descriptor = new Properties();
        try (var input = Files.newInputStream(Path.of("src", "main", "resources", "aura-extension.properties"))) {
            descriptor.load(input);
        }

        assertEquals("dialogengine", descriptor.getProperty("id"));
        assertEquals("ai.resourcepack.dialogs.aura.DialogEngineExtension", descriptor.getProperty("main"));
        assertFalse(Files.exists(Path.of("src", "main", "resources", "plugin.yml")));
    }

    @Test
    void drawnManifestsReferenceBundledFiles() throws IOException {
        assertManifest("aura_dialogengine");
        // Sample/draft dialogs are not shipped (owner decision
        // 2026-12-18): nothing under a samples namespace in the jar.
        assertFalse(Files.exists(Path.of("src", "main", "resources",
                "dialogs", "samples")));
        assertFalse(Files.exists(Path.of("src", "main", "resources",
                "drawn", "samples")));
    }

    private static void assertManifest(String namespace) throws IOException {
        Path root = Path.of("src", "main", "resources", "drawn", namespace);
        Set<String> entries = new HashSet<>();

        for (String line : Files.readAllLines(root.resolve("files.txt"))) {
            String entry = line.trim().replace('\\', '/');
            if (entry.isEmpty()) continue;

            Path relative = Path.of(entry).normalize();
            assertFalse(relative.isAbsolute(), entry);
            assertFalse(relative.startsWith(".."), entry);
            assertTrue(entries.add(entry), "Duplicate drawn resource: " + entry);
            assertTrue(Files.isRegularFile(root.resolve(relative)), "Missing drawn resource: " + entry);
        }

        assertFalse(entries.isEmpty());
    }
}
