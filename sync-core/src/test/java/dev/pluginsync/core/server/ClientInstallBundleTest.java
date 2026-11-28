package dev.pluginsync.core.server;

import dev.pluginsync.core.config.ClientConfig;
import dev.pluginsync.core.json.JsonCodec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientInstallBundleTest {

    private static final String PREFIX = "daedens-server-syncificator-forge-1.18.2-";

    private static ClientInstallBundle bundle(Path modsDir, String serverName) {
        return new ClientInstallBundle(modsDir, PREFIX, "Forge 1.18.2", serverName, "10.0.0.5", 25585, () -> 25570);
    }

    @Test
    void picksTheNewestJarByVersionNotByName(@TempDir Path modsDir) throws Exception {
        // "0.1.10" sorts before "0.1.9" as a string - the exact mix-up a lingering post-update jar causes.
        Files.writeString(modsDir.resolve(PREFIX + "0.1.9.jar"), "old");
        Files.writeString(modsDir.resolve(PREFIX + "0.1.10.jar"), "new");
        Files.writeString(modsDir.resolve("daedens-server-syncificator-forge-1.20.1-9.9.9.jar"), "other loader");
        Files.writeString(modsDir.resolve("jei.jar"), "unrelated");

        Optional<Path> jar = bundle(modsDir, "S").currentJar();

        assertEquals(PREFIX + "0.1.10.jar", jar.orElseThrow().getFileName().toString());
    }

    @Test
    void noJarWhenNoneMatchesThePrefix(@TempDir Path modsDir) throws Exception {
        Files.writeString(modsDir.resolve("jei.jar"), "unrelated");

        assertTrue(bundle(modsDir, "S").currentJar().isEmpty());
    }

    @Test
    void zipHoldsTheJarAndAConfigPointingAtThisServer(@TempDir Path modsDir) throws Exception {
        Path jar = Files.writeString(modsDir.resolve(PREFIX + "0.1.7.jar"), "jar bytes");
        ClientInstallBundle bundle = bundle(modsDir, "Vault Hunters");

        Map<String, byte[]> entries = unzip(bundle.buildZip(jar));

        assertEquals("jar bytes", new String(entries.get("mods/" + PREFIX + "0.1.7.jar"), StandardCharsets.UTF_8));
        assertTrue(entries.containsKey("INSTALL.txt"));
        ClientConfig config = JsonCodec.fromJson(new String(
                entries.get("config/" + ClientInstallBundle.CLIENT_CONFIG_FILE_NAME), StandardCharsets.UTF_8), ClientConfig.class);
        assertEquals("10.0.0.5", config.serverHost());
        assertEquals(25585, config.syncPort());
        assertEquals(25570, config.minecraftPort(), "game port comes from the supplier, read at request time");
        assertEquals("Vault Hunters", config.serverListName());
        assertTrue(config.enabled());
    }

    @Test
    void zipFileNameIsHeaderSafe(@TempDir Path modsDir) {
        assertEquals("Vault-Hunters-syncificator.zip", bundle(modsDir, "Vault Hunters").zipFileName());
        assertEquals("a-b-syncificator.zip", bundle(modsDir, "  \"a\"/b; ").zipFileName());
        assertEquals("10.0.0.5-syncificator.zip", bundle(modsDir, "").zipFileName(),
                "falls back to the host when the server has no name");
    }

    @Test
    void pageEscapesTheServerName(@TempDir Path modsDir) {
        String html = bundle(modsDir, "<script>x</script>").pageHtml();

        assertFalse(html.contains("<script>x"));
        assertTrue(html.contains("&lt;script&gt;x"));
        assertTrue(html.contains(ClientInstallBundle.ZIP_PATH));
        assertTrue(html.contains(ClientInstallBundle.JAR_PATH));
    }

    private static Map<String, byte[]> unzip(byte[] zipBytes) throws Exception {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(zipBytes), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                entries.put(entry.getName(), zip.readAllBytes());
            }
        }
        return entries;
    }
}
