package dev.pluginsync.core.server;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.pluginsync.core.json.JsonCodec;
import dev.pluginsync.core.model.SyncManifest;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

/**
 * Lightweight companion HTTP server, built entirely on the JDK's own {@code com.sun.net.httpserver}
 * (no extra runtime dependency, safe to embed in a Forge/NeoForge server mod). Serves the sync
 * manifest and raw mod file bytes as the guaranteed direct-download fallback, and - when given a
 * {@link ClientInstallBundle} - the install page, jar and zip for players who don't have the mod yet.
 */
public final class ManifestHttpServer implements AutoCloseable {

    private final HttpServer httpServer;
    private final Path modsDir;

    public ManifestHttpServer(String bindAddress, int port, Path modsDir, Supplier<SyncManifest> manifestSupplier) throws IOException {
        this(bindAddress, port, modsDir, manifestSupplier, null);
    }

    /** @param installBundle null to serve only the manifest and files, as before */
    public ManifestHttpServer(String bindAddress, int port, Path modsDir, Supplier<SyncManifest> manifestSupplier,
                              ClientInstallBundle installBundle) throws IOException {
        this.modsDir = modsDir.toAbsolutePath().normalize();
        this.httpServer = HttpServer.create(new InetSocketAddress(bindAddress, port), 0);
        this.httpServer.setExecutor(Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "daedens-server-syncificator-http");
            thread.setDaemon(true);
            return thread;
        }));
        this.httpServer.createContext("/daedens-server-syncificator/v1/manifest", exchange -> handleManifest(exchange, manifestSupplier));
        this.httpServer.createContext("/daedens-server-syncificator/v1/files/", this::handleFile);
        if (installBundle != null) {
            // HttpServer routes to the longest matching context, so client.jar / client.zip never
            // reach the page handler - but anything else under the page's prefix ("/clientX") would,
            // which is why each handler checks for its exact path.
            this.httpServer.createContext(ClientInstallBundle.PAGE_PATH, exchange -> handleInstallPage(exchange, installBundle));
            this.httpServer.createContext(ClientInstallBundle.JAR_PATH, exchange -> handleInstallJar(exchange, installBundle));
            this.httpServer.createContext(ClientInstallBundle.ZIP_PATH, exchange -> handleInstallZip(exchange, installBundle));
        }
    }

    public void start() {
        httpServer.start();
    }

    @Override
    public void close() {
        httpServer.stop(0);
    }

    public int port() {
        return httpServer.getAddress().getPort();
    }

    private static final String FILES_CONTEXT_PREFIX = "/daedens-server-syncificator/v1/files/";

    private void handleManifest(HttpExchange exchange, Supplier<SyncManifest> manifestSupplier) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendError(exchange, 405, "Method Not Allowed");
            return;
        }

        byte[] body;
        try {
            body = JsonCodec.toJson(manifestSupplier.get()).getBytes(StandardCharsets.UTF_8);
        } catch (RuntimeException e) {
            sendError(exchange, 500, "Internal Server Error building manifest");
            return;
        }

        exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    private void handleFile(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendError(exchange, 405, "Method Not Allowed");
            return;
        }

        // getPath() has already percent-decoded the URI, so this must NOT be decoded again:
        // URLDecoder applies form-encoding rules, where '+' means space - which silently rewrote
        // "fabric-api-0.116.7+2.2.4.jar" to "fabric-api-0.116.7 2.2.4.jar" and 404'd every mod
        // whose version string contains a '+'. Decoding twice is also how %252F sneaks a '/' past
        // a traversal check, though the guards below are what actually stop that.
        String path = exchange.getRequestURI().getPath();
        if (!path.startsWith(FILES_CONTEXT_PREFIX)) {
            sendError(exchange, 400, "Bad Request");
            return;
        }
        String fileName = path.substring(FILES_CONTEXT_PREFIX.length());

        // Reject anything that isn't a bare *.jar file name - no traversal, no subdirectories, and
        // nothing else in the mods folder is ever exposed through this endpoint.
        if (fileName.isEmpty()
                || fileName.contains("/")
                || fileName.contains("\\")
                || fileName.contains("..")
                || !fileName.toLowerCase(java.util.Locale.ROOT).endsWith(".jar")) {
            sendError(exchange, 400, "Bad Request");
            return;
        }

        Path target = modsDir.resolve(fileName).normalize();
        if (!target.startsWith(modsDir) || !Files.isRegularFile(target)) {
            sendError(exchange, 404, "Not Found");
            return;
        }

        exchange.getResponseHeaders().add("Content-Type", "application/java-archive");
        exchange.sendResponseHeaders(200, Files.size(target));
        try (OutputStream out = exchange.getResponseBody()) {
            Files.copy(target, out);
        }
    }

    private void handleInstallPage(HttpExchange exchange, ClientInstallBundle bundle) throws IOException {
        if (!isGetFor(exchange, ClientInstallBundle.PAGE_PATH)) {
            return;
        }
        byte[] body = bundle.pageHtml().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    private void handleInstallJar(HttpExchange exchange, ClientInstallBundle bundle) throws IOException {
        if (!isGetFor(exchange, ClientInstallBundle.JAR_PATH)) {
            return;
        }
        Optional<Path> jar = bundle.currentJar();
        if (jar.isEmpty()) {
            sendError(exchange, 404, "Not Found");
            return;
        }
        exchange.getResponseHeaders().add("Content-Type", "application/java-archive");
        exchange.getResponseHeaders().add("Content-Disposition", attachment(jar.get().getFileName().toString()));
        exchange.sendResponseHeaders(200, Files.size(jar.get()));
        try (OutputStream out = exchange.getResponseBody()) {
            Files.copy(jar.get(), out);
        }
    }

    private void handleInstallZip(HttpExchange exchange, ClientInstallBundle bundle) throws IOException {
        if (!isGetFor(exchange, ClientInstallBundle.ZIP_PATH)) {
            return;
        }
        Optional<Path> jar = bundle.currentJar();
        if (jar.isEmpty()) {
            sendError(exchange, 404, "Not Found");
            return;
        }
        byte[] body = bundle.buildZip(jar.get());
        exchange.getResponseHeaders().add("Content-Type", "application/zip");
        exchange.getResponseHeaders().add("Content-Disposition", attachment(bundle.zipFileName()));
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    /** Sends the error itself and returns false unless this is a GET for exactly {@code path}. */
    private boolean isGetFor(HttpExchange exchange, String path) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendError(exchange, 405, "Method Not Allowed");
            return false;
        }
        if (!path.equals(exchange.getRequestURI().getPath())) {
            sendError(exchange, 404, "Not Found");
            return false;
        }
        return true;
    }

    /** Jar names never contain quotes (they're plain mods-folder file names), but keep the header well-formed regardless. */
    private static String attachment(String fileName) {
        return "attachment; filename=\"" + fileName.replace("\"", "") + "\"";
    }

    private void sendError(HttpExchange exchange, int code, String message) throws IOException {
        byte[] body = message.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(code, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }
}
