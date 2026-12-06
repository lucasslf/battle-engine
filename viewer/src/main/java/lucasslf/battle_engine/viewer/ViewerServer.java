package lucasslf.battle_engine.viewer;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * HTTP + SSE server for the local viewer. Binds 127.0.0.1 only, on
 * an ephemeral port unless told otherwise, and requires a random
 * per-launch token on every request ({@code ?token=} or the
 * {@code X-Viewer-Token} header) so other local processes/pages
 * cannot drive it. JDK {@code com.sun.net.httpserver} only — no
 * dependencies.
 *
 * <p>Replay and live battles share one event pipeline: recording
 * JSON Lines relayed as Server-Sent Events, one {@code data:} per
 * recording line, plus {@code viewer_*} meta events (stream end,
 * child exit/stderr) that are not part of the recording.
 */
final class ViewerServer {

    static final String VERSION = "1.1.0";

    private final HttpServer server;
    private final String token;
    private final ConfigStore config;
    private final Map<String, BattleProcess> battles = new ConcurrentHashMap<>();
    private final Watcher watcher = new Watcher();

    ViewerServer(int port, ConfigStore config) throws IOException {
        this.config = config;
        this.token = newToken();
        server = HttpServer.create(
                new InetSocketAddress("127.0.0.1", port), 0);
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "battle-viewer-http");
            t.setDaemon(true);
            return t;
        }));
        server.createContext("/", this::handle);
    }

    void start() {
        server.start();
    }

    void stop() {
        watcher.stop();
        battles.values().forEach(BattleProcess::stop);
        server.stop(0);
    }

    int port() {
        return server.getAddress().getPort();
    }

    String url() {
        return "http://127.0.0.1:" + port() + "/?token=" + token;
    }

    String token() {
        return token;
    }

    private static String newToken() {
        byte[] bytes = new byte[24];
        new SecureRandom().nextBytes(bytes);
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------ routing

    /** Package-private so the self-test can drive routing in-process. */
    void handle(HttpExchange exchange) {
        try {
            if (!authorized(exchange)) {
                sendJson(exchange, 401, Map.of("error",
                        "missing or bad viewer token — open the URL printed at launch"));
                return;
            }
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            switch (path) {
                case "/" -> sendResource(exchange, "/web/index.html",
                        "text/html; charset=utf-8", true);
                case "/app.js" -> sendResource(exchange, "/web/app.js",
                        "text/javascript; charset=utf-8", false);
                case "/style.css" -> sendResource(exchange, "/web/style.css",
                        "text/css; charset=utf-8", false);
                case "/api/state" -> sendJson(exchange, 200, state());
                case "/api/scan" -> scan(exchange);
                case "/api/samples" -> samples(exchange);
                case "/api/replay/events" -> replayEvents(exchange);
                case "/api/battle" -> startBattle(exchange);
                case "/api/battle/events" -> battleEvents(exchange);
                case "/api/battle/control" -> battleControl(exchange);
                case "/api/battle/save" -> saveRecording(exchange);
                case "/api/presets" -> presets(exchange, method);
                case "/api/watch" -> watch(exchange, method);
                default -> sendJson(exchange, 404,
                        Map.of("error", "not found: " + path));
            }
        } catch (IllegalArgumentException e) {
            quietJson(exchange, 400, e.getMessage());
        } catch (Exception e) {
            quietJson(exchange, 500, String.valueOf(e));
        }
    }

    private boolean authorized(HttpExchange exchange) {
        String provided = query(exchange).get("token");
        if (provided == null) {
            provided = exchange.getRequestHeaders().getFirst("X-Viewer-Token");
        }
        if (provided == null) {
            return false;
        }
        return MessageDigest.isEqual(
                provided.getBytes(StandardCharsets.UTF_8),
                token.getBytes(StandardCharsets.UTF_8));
    }

    private Map<String, Object> state() {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("version", VERSION);
        state.put("configDir", config.dir.toString());
        state.put("history", config.history());
        state.put("presets", config.presets());
        List<String> dirs = config.scanDirs();
        if (dirs.isEmpty()) {
            dirs = List.of(Path.of("").toAbsolutePath().toString());
        }
        state.put("scanDirs", dirs);
        return state;
    }

    private void scan(HttpExchange exchange) throws IOException {
        Map<String, Object> body = readBody(exchange);
        List<String> dirs = Json.stringList(body, "dirs");
        if (dirs.isEmpty()) {
            dirs = config.scanDirs();
        }
        config.setScanDirs(dirs);
        List<Path> paths = new ArrayList<>();
        for (String dir : dirs) {
            paths.add(expandHome(dir));
        }
        List<Object> robots = new ArrayList<>();
        for (RobotScanner.RobotInfo info : RobotScanner.scan(paths)) {
            robots.add(info.toJson());
        }
        sendJson(exchange, 200, Map.of("robots", robots));
    }

    private void samples(HttpExchange exchange) throws IOException {
        try {
            List<Path> jars = SampleRobots.ensureJars(config.dir);
            List<Object> robots = new ArrayList<>();
            for (Path jar : jars) {
                robots.add(RobotScanner.inspect(jar).toJson());
            }
            sendJson(exchange, 200, Map.of("robots", robots));
        } catch (IOException e) {
            sendJson(exchange, 500, Map.of("error", e.getMessage()));
        }
    }

    // ------------------------------------------------------------ replay

    private void replayEvents(HttpExchange exchange) throws IOException {
        String pathText = query(exchange).get("path");
        if (pathText == null || pathText.isBlank()) {
            throw new IllegalArgumentException("replay needs ?path=");
        }
        Path path = expandHome(pathText);
        if (!Files.isRegularFile(path)) {
            sendJson(exchange, 404,
                    Map.of("error", "recording not found: " + path));
            return;
        }
        beginSse(exchange);
        try (OutputStream out = exchange.getResponseBody();
             BufferedReader in = openRecording(path)) {
            String line;
            long count = 0;
            while ((line = in.readLine()) != null) {
                if (!line.isBlank()) {
                    sendSse(out, line);
                    count++;
                }
            }
            sendSse(out, "{\"type\":\"viewer_stream_end\",\"events\":"
                    + count + "}");
        } catch (IOException e) {
            // Client went away mid-replay; nothing to report to.
        }
    }

    static BufferedReader openRecording(Path path) throws IOException {
        InputStream in = Files.newInputStream(path);
        if (path.getFileName().toString().endsWith(".gz")) {
            in = new GZIPInputStream(in);
        }
        return new BufferedReader(
                new InputStreamReader(in, StandardCharsets.UTF_8));
    }

    // ------------------------------------------------------------ live battle

    private void startBattle(HttpExchange exchange) throws IOException {
        Map<String, Object> setup = readBody(exchange);
        List<String> robots = Json.stringList(setup, "robots");
        if (robots.size() < 2) {
            throw new IllegalArgumentException(
                    "pick at least 2 robots (melee: pick more)");
        }
        List<String> normalized = new ArrayList<>();
        for (String robot : robots) {
            Path jar = expandHome(robot).toAbsolutePath();
            if (!Files.isRegularFile(jar)) {
                throw new IllegalArgumentException("robot jar not found: " + robot);
            }
            normalized.add(jar.toString());
        }
        setup.put("robots", normalized);
        long seed = setup.containsKey("seed")
                && setup.get("seed") != null
                && !String.valueOf(setup.get("seed")).isBlank()
                ? Json.lng(setup, "seed", 0)
                : new SecureRandom().nextLong();
        String id = UUID.randomUUID().toString();
        BattleProcess battle = new BattleProcess(id, setup, seed);
        battles.put(id, battle);
        battle.start();

        Map<String, Object> historyEntry = new LinkedHashMap<>();
        historyEntry.put("at", System.currentTimeMillis());
        historyEntry.put("seed", Long.toString(seed));
        historyEntry.put("setup", setup);
        config.addHistory(historyEntry);

        Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("id", id);
        reply.put("seed", Long.toString(seed));
        sendJson(exchange, 200, reply);
    }

    private void battleEvents(HttpExchange exchange) throws IOException {
        BattleProcess battle = battle(exchange);
        beginSse(exchange);
        try (OutputStream out = exchange.getResponseBody()) {
            // Tail the tee file from the start: late joiners and
            // reconnects see the whole battle so far, then live.
            long offset = 0;
            StringBuilder pending = new StringBuilder();
            while (true) {
                byte[] chunk;
                try (InputStream in = Files.newInputStream(battle.recordingFile)) {
                    in.skipNBytes(offset);
                    chunk = in.readAllBytes();
                }
                if (chunk.length > 0) {
                    offset += chunk.length;
                    pending.append(new String(chunk, StandardCharsets.UTF_8));
                    int newline;
                    while ((newline = pending.indexOf("\n")) >= 0) {
                        String line = pending.substring(0, newline);
                        pending.delete(0, newline + 1);
                        if (!line.isBlank()) {
                            sendSse(out, line);
                        }
                    }
                }
                if (battle.finished) {
                    // One last drain pass, then report exit + stderr
                    // so a bad jar / robot crash surfaces in the UI.
                    if (chunk.length == 0) {
                        Map<String, Object> end = new LinkedHashMap<>();
                        end.put("type", "viewer_stream_end");
                        end.put("exitCode", battle.exitCode);
                        end.put("stderr", battle.stderrTail());
                        if (battle.error != null) {
                            end.put("error", battle.error);
                        }
                        sendSse(out, Json.stringify(end));
                        return;
                    }
                    continue;
                }
                if (chunk.length == 0) {
                    Thread.sleep(50);
                }
            }
        } catch (IOException | InterruptedException e) {
            // Client disconnected; battle keeps running server-side.
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void battleControl(HttpExchange exchange) throws IOException {
        Map<String, Object> body = readBody(exchange);
        BattleProcess battle = battles.get(Json.str(body, "id", ""));
        if (battle == null) {
            sendJson(exchange, 404, Map.of("error", "unknown battle id"));
            return;
        }
        String action = Json.str(body, "action", "");
        switch (action) {
            case "pause" -> battle.control("pause");
            case "resume", "play" -> battle.control("resume");
            case "step" -> battle.control(
                    "step " + (long) Json.num(body, "value", 1));
            case "speed" -> battle.control(
                    "speed " + Json.num(body, "value", 30));
            case "stop" -> battle.stop();
            default -> throw new IllegalArgumentException(
                    "unknown control action: " + action);
        }
        sendJson(exchange, 200, Map.of("ok", true));
    }

    private void saveRecording(HttpExchange exchange) throws IOException {
        Map<String, Object> body = readBody(exchange);
        BattleProcess battle = battles.get(Json.str(body, "id", ""));
        if (battle == null) {
            sendJson(exchange, 404, Map.of("error", "unknown battle id"));
            return;
        }
        String pathText = Json.str(body, "path", "");
        if (pathText.isBlank()) {
            throw new IllegalArgumentException("save needs a path");
        }
        Path target = expandHome(pathText);
        if (target.getParent() != null) {
            Files.createDirectories(target.getParent());
        }
        try (InputStream in = Files.newInputStream(battle.recordingFile);
             OutputStream out = target.getFileName().toString().endsWith(".gz")
                     ? new GZIPOutputStream(Files.newOutputStream(target))
                     : Files.newOutputStream(target)) {
            in.transferTo(out);
        }
        sendJson(exchange, 200, Map.of("ok", true, "path", target.toString()));
    }

    private BattleProcess battle(HttpExchange exchange) {
        BattleProcess battle = battles.get(query(exchange).getOrDefault("id", ""));
        if (battle == null) {
            throw new IllegalArgumentException("unknown battle id");
        }
        return battle;
    }

    // ------------------------------------------------------------ presets + watch

    private void presets(HttpExchange exchange, String method) throws IOException {
        if ("GET".equals(method)) {
            sendJson(exchange, 200, Map.of("presets", config.presets()));
            return;
        }
        Map<String, Object> body = readBody(exchange);
        String name = Json.str(body, "name", "").trim();
        if (name.isEmpty()) {
            throw new IllegalArgumentException("preset needs a name");
        }
        if (Json.bool(body, "delete", false)) {
            config.deletePreset(name);
        } else {
            Object setup = body.get("setup");
            if (!(setup instanceof Map)) {
                throw new IllegalArgumentException("preset needs a setup object");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> setupMap = (Map<String, Object>) setup;
            config.savePreset(name, setupMap);
        }
        sendJson(exchange, 200, Map.of("presets", config.presets()));
    }

    private void watch(HttpExchange exchange, String method) throws IOException {
        if ("GET".equals(method)) {
            sendJson(exchange, 200, watcher.status());
            return;
        }
        Map<String, Object> body = readBody(exchange);
        boolean enabled = Json.bool(body, "enabled", false);
        List<Path> jars = new ArrayList<>();
        for (String robot : Json.stringList(body, "robots")) {
            jars.add(expandHome(robot));
        }
        watcher.configure(enabled, jars);
        sendJson(exchange, 200, watcher.status());
    }

    /**
     * Polls selected jar mtimes; a debounced change bumps the
     * generation counter the page polls, and the page re-runs the
     * battle with the same setup/seed. Polling (not WatchService)
     * keeps behaviour identical across OSes and filesystems.
     */
    private static final class Watcher {
        private List<Path> jars = List.of();
        private Map<Path, Long> mtimes = Map.of();
        private boolean enabled;
        private long generation;
        private long pendingSince;
        private Thread thread;

        synchronized void configure(boolean enabled, List<Path> jars) {
            this.enabled = enabled;
            this.jars = jars;
            this.mtimes = snapshot(jars);
            this.pendingSince = 0;
            if (enabled && thread == null) {
                thread = new Thread(this::loop, "battle-viewer-watch");
                thread.setDaemon(true);
                thread.start();
            }
        }

        synchronized Map<String, Object> status() {
            Map<String, Object> status = new LinkedHashMap<>();
            status.put("enabled", enabled);
            status.put("generation", generation);
            return status;
        }

        synchronized void stop() {
            enabled = false;
            if (thread != null) {
                thread.interrupt();
            }
        }

        private void loop() {
            while (true) {
                try {
                    Thread.sleep(400);
                } catch (InterruptedException e) {
                    return;
                }
                synchronized (this) {
                    if (!enabled || jars.isEmpty()) {
                        continue;
                    }
                    Map<Path, Long> now = snapshot(jars);
                    if (!now.equals(mtimes)) {
                        // Debounce: wait for the build to settle
                        // (800 ms with no further change) so we do
                        // not re-run against a half-written jar.
                        if (pendingSince == 0) {
                            pendingSince = System.currentTimeMillis();
                            mtimes = now;
                            continue;
                        }
                        mtimes = now;
                        pendingSince = System.currentTimeMillis();
                        continue;
                    }
                    if (pendingSince != 0
                            && System.currentTimeMillis() - pendingSince >= 800) {
                        pendingSince = 0;
                        generation++;
                    }
                }
            }
        }

        private static Map<Path, Long> snapshot(List<Path> jars) {
            Map<Path, Long> out = new LinkedHashMap<>();
            for (Path jar : jars) {
                try {
                    out.put(jar, Files.getLastModifiedTime(jar).toMillis()
                            * 31 + Files.size(jar));
                } catch (IOException e) {
                    out.put(jar, -1L);
                }
            }
            return out;
        }
    }

    // ------------------------------------------------------------ plumbing

    static Path expandHome(String path) {
        if (path.equals("~")) {
            return Path.of(System.getProperty("user.home"));
        }
        if (path.startsWith("~/")) {
            return Path.of(System.getProperty("user.home"), path.substring(2));
        }
        return Path.of(path);
    }

    private Map<String, String> query(HttpExchange exchange) {
        Map<String, String> out = new LinkedHashMap<>();
        String raw = exchange.getRequestURI().getRawQuery();
        if (raw == null) {
            return out;
        }
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                out.put(URLDecoder.decode(pair.substring(0, eq),
                                StandardCharsets.UTF_8),
                        URLDecoder.decode(pair.substring(eq + 1),
                                StandardCharsets.UTF_8));
            }
        }
        return out;
    }

    private Map<String, Object> readBody(HttpExchange exchange) throws IOException {
        String text = new String(exchange.getRequestBody().readAllBytes(),
                StandardCharsets.UTF_8);
        if (text.isBlank()) {
            return new LinkedHashMap<>();
        }
        return Json.parseObject(text);
    }

    private void sendResource(HttpExchange exchange, String resource,
                              String contentType, boolean injectToken)
            throws IOException {
        try (InputStream in = ViewerServer.class.getResourceAsStream(resource)) {
            if (in == null) {
                sendJson(exchange, 500,
                        Map.of("error", "missing resource " + resource));
                return;
            }
            byte[] bytes = in.readAllBytes();
            if (injectToken) {
                bytes = new String(bytes, StandardCharsets.UTF_8)
                        .replace("__VIEWER_TOKEN__", token)
                        .getBytes(StandardCharsets.UTF_8);
            }
            exchange.getResponseHeaders().set("Content-Type", contentType);
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        }
    }

    private void sendJson(HttpExchange exchange, int status, Object body)
            throws IOException {
        byte[] bytes = Json.stringify(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type",
                "application/json; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private void quietJson(HttpExchange exchange, int status, String message) {
        try {
            sendJson(exchange, status,
                    Map.of("error", message == null ? "error" : message));
        } catch (Exception ignored) {
            // Headers may already be sent (SSE); nothing to do.
        }
    }

    private void beginSse(HttpExchange exchange) throws IOException {
        exchange.getResponseHeaders().set("Content-Type",
                "text/event-stream; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(200, 0);
    }

    private static void sendSse(OutputStream out, String jsonLine)
            throws IOException {
        out.write(("data: " + jsonLine + "\n\n")
                .getBytes(StandardCharsets.UTF_8));
        out.flush();
    }
}
