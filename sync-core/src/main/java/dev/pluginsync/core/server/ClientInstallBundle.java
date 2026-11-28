package dev.pluginsync.core.server;

import dev.pluginsync.core.config.ClientConfig;
import dev.pluginsync.core.json.JsonCodec;
import dev.pluginsync.core.scan.ModsFolderScanner;
import dev.pluginsync.core.selfupdate.Versions;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Locale;
import java.util.Optional;
import java.util.function.IntSupplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * What the server hands a player who doesn't have this mod yet - the one step syncing can't do for
 * them, because nothing can put a mod on a client that doesn't already run one.
 *
 * <p>Three things, all served by {@link ManifestHttpServer}:
 * <ul>
 *   <li>{@link #PAGE_PATH} - a small install page, which is what the in-game join message links to;
 *   <li>{@link #JAR_PATH} - this mod's current jar, under a URL that never changes between versions;
 *   <li>{@link #ZIP_PATH} - that jar plus a client config already pointing at this server, laid out
 *       as {@code mods/} and {@code config/} so it extracts straight into an instance folder.
 * </ul>
 *
 * <p>"Current jar" is looked up in the mods folder by this loader's file-name prefix on every request,
 * not fixed at startup: a self-update swaps the jar while the server keeps running, and the newest
 * one on disk is the one clients will be synced to anyway.
 */
public final class ClientInstallBundle {

    public static final String PAGE_PATH = "/daedens-server-syncificator/v1/client";
    public static final String JAR_PATH = PAGE_PATH + ".jar";
    public static final String ZIP_PATH = PAGE_PATH + ".zip";

    /** Must match the loaders' {@code ClientSyncManager.CONFIG_FILE_NAME}. */
    public static final String CLIENT_CONFIG_FILE_NAME = "daedens-server-syncificator-client.json";

    private final Path modsDir;
    private final String jarNamePrefix;
    private final String loaderLabel;
    private final String serverName;
    private final String publicHost;
    private final int syncPort;
    private final IntSupplier minecraftPort;

    /**
     * @param jarNamePrefix this loader's release file-name prefix, e.g.
     *     {@code "daedens-server-syncificator-forge-1.18.2-"} (the same one self-update sweeps by)
     * @param loaderLabel   shown on the install page, e.g. {@code "Forge 1.18.2"}
     * @param minecraftPort the game port to write into the client config; read per request, because
     *     a loader only learns its own port once the server has finished starting
     */
    public ClientInstallBundle(Path modsDir, String jarNamePrefix, String loaderLabel, String serverName,
                               String publicHost, int syncPort, IntSupplier minecraftPort) {
        this.modsDir = modsDir.toAbsolutePath().normalize();
        this.jarNamePrefix = jarNamePrefix;
        this.loaderLabel = loaderLabel;
        this.serverName = serverName == null ? "" : serverName.trim();
        this.publicHost = publicHost;
        this.syncPort = syncPort;
        this.minecraftPort = minecraftPort;
    }

    /** Absolute URL of the install page, for linking to from chat. */
    public static String pageUrl(String publicHost, int syncPort) {
        return "http://" + publicHost + ":" + syncPort + PAGE_PATH;
    }

    /**
     * The newest jar in the mods folder carrying this loader's prefix. Normally there's exactly one;
     * right after a self-update the old one can linger until the server exits, which is why this
     * picks by version rather than taking whichever the directory listing returns first.
     */
    public Optional<Path> currentJar() throws IOException {
        return ModsFolderScanner.listJarNames(modsDir).stream()
                .filter(name -> name.startsWith(jarNamePrefix))
                .max(Comparator.<String, String>comparing(this::versionOf, Versions::compare)
                        .thenComparing(Comparator.naturalOrder()))
                .map(modsDir::resolve)
                .filter(Files::isRegularFile);
    }

    private String versionOf(String jarName) {
        String rest = jarName.substring(jarNamePrefix.length());
        return rest.toLowerCase(Locale.ROOT).endsWith(".jar") ? rest.substring(0, rest.length() - 4) : rest;
    }

    /** The config a fresh client should start with: this server, its ports, its name in the server list. */
    public ClientConfig clientConfig() {
        ClientConfig config = ClientConfig.create(publicHost, syncPort, minecraftPort.getAsInt());
        config.setServerListName(serverName);
        return config.normalize();
    }

    /** Zip of {@code mods/<jar>}, {@code config/<client config>} and a short INSTALL.txt. */
    public byte[] buildZip(Path jar) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
            zip.putNextEntry(new ZipEntry("mods/" + jar.getFileName()));
            Files.copy(jar, zip);
            zip.closeEntry();

            zip.putNextEntry(new ZipEntry("config/" + CLIENT_CONFIG_FILE_NAME));
            zip.write(JsonCodec.toJson(clientConfig()).getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();

            zip.putNextEntry(new ZipEntry("INSTALL.txt"));
            zip.write(installText().getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return bytes.toByteArray();
    }

    /** e.g. {@code "Vault-Hunters-syncificator.zip"}; safe to put in a Content-Disposition header. */
    public String zipFileName() {
        String safe = displayName().replaceAll("[^A-Za-z0-9._-]+", "-").replaceAll("^-+|-+$", "");
        return (safe.isEmpty() ? "server" : safe) + "-syncificator.zip";
    }

    private String displayName() {
        return serverName.isEmpty() ? publicHost : serverName;
    }

    private String installText() {
        return "Daeden's Server Syncificator for " + displayName() + " (" + loaderLabel + ")\r\n"
                + "\r\n"
                + "1. Open your Minecraft instance folder - the one that contains the 'mods' folder.\r\n"
                + "   (CurseForge app: click the three dots on the profile > Open Folder.)\r\n"
                + "2. Extract this zip into it, so the jar lands in 'mods' and the .json in 'config'.\r\n"
                + "3. Start Minecraft. It downloads this server's mods, then restarts once.\r\n";
    }

    public String pageHtml() {
        String name = escape(displayName());
        String loader = escape(loaderLabel);
        return """
                <!doctype html>
                <html lang="en">
                <head>
                <meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <title>Install Syncificator - %1$s</title>
                <style>
                  :root { color-scheme: light dark; --bg: #f7f7f5; --fg: #1d1d1b; --muted: #5d5d58; --card: #fff;
                          --line: #deded8; --accent: #2f6f4f; --accent-fg: #fff; }
                  @media (prefers-color-scheme: dark) {
                    :root { --bg: #161615; --fg: #ececea; --muted: #a3a39d; --card: #20201e; --line: #34342f;
                            --accent: #6fbf8f; --accent-fg: #0c1a12; }
                  }
                  body { margin: 0; background: var(--bg); color: var(--fg);
                         font: 16px/1.5 system-ui, -apple-system, "Segoe UI", sans-serif; }
                  main { max-width: 36rem; margin: 0 auto; padding: 2.5rem 1rem; }
                  h1 { font-size: 1.5rem; line-height: 1.25; margin: 0 0 .25rem; }
                  .sub { color: var(--muted); margin: 0 0 1.75rem; }
                  .card { background: var(--card); border: 1px solid var(--line); border-radius: 10px; padding: 1.25rem; }
                  ol { margin: 0; padding-left: 1.25rem; }
                  li + li { margin-top: .6rem; }
                  .btn { display: inline-block; background: var(--accent); color: var(--accent-fg); text-decoration: none;
                         font-weight: 600; padding: .65rem 1.1rem; border-radius: 8px; margin: 1.25rem 0 0; }
                  .alt { color: var(--muted); font-size: .9rem; margin-top: 1.5rem; }
                  a { color: var(--accent); }
                  code { font-size: .9em; }
                </style>
                </head>
                <body>
                <main>
                  <h1>Keep your mods in sync with %1$s</h1>
                  <p class="sub">Daeden's Server Syncificator for %2$s downloads this server's mods for you before
                  you connect, and keeps them up to date from then on.</p>
                  <div class="card">
                    <ol>
                      <li>Download the zip below.</li>
                      <li>Open your Minecraft instance folder, the one with the <code>mods</code> folder in it.
                        In the CurseForge app: the three dots on the profile, then <em>Open Folder</em>.</li>
                      <li>Extract the zip into that folder, so the jar lands in <code>mods</code> and the settings
                        file in <code>config</code>.</li>
                      <li>Start Minecraft. It downloads the server's mods and restarts once.</li>
                    </ol>
                    <a class="btn" href="%3$s">Download for %1$s</a>
                  </div>
                  <p class="alt">Only want the mod? <a href="%4$s">Download the jar</a>, put it in <code>mods</code>,
                  and set this server in its config screen (Mods &gt; Daeden's Server Syncificator &gt; Config).</p>
                </main>
                </body>
                </html>
                """.formatted(name, loader, ZIP_PATH, JAR_PATH);
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
