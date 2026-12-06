package lucasslf.battle_engine.viewer;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpPrincipal;
import java.io.ByteArrayInputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

/**
 * Plain-Java smoke test (zero test dependencies, like the engine):
 * server starts, token auth, sample robots build, scan (incl. bad
 * jar), replay of the golden fixture (plain + gz), a live battle
 * vs sample robots over SSE, pause/step/stop control, save
 * recording, presets/history/watch, and the headless runner CLI.
 */
public final class ViewerSelfTest {

    private static int checks;

    public static void main(String[] args) throws Exception {
        Path configDir = Files.createTempDirectory("battle-viewer-test-");
        ViewerServer server = new ViewerServer(0, new ConfigStore(configDir));
        server.start();
        String token = server.token();
        check(server.port() > 0, "server bound on 127.0.0.1:" + server.port());
        try {
            run(server, token, configDir);
        } finally {
            server.stop();
        }
        System.out.println("ViewerSelfTest: " + checks + " checks passed");
    }

    private static void run(ViewerServer server, String token,
                            Path configDir) throws Exception {
        // Token auth.
        check(get(server, "/api/state").status == 401,
                "no token -> 401");
        check(get(server, "/api/state?token=wrong").status == 401,
                "bad token -> 401");
        Response index = get(server, "/?token=" + token);
        check(index.status == 200 && index.body.contains(token),
                "index serves with token injected");
        check(get(server, "/app.js?token=" + token).body
                        .contains("paintByFrame"),
                "app.js serves");
        Map<String, Object> state = Json.parseObject(
                get(server, "/api/state?token=" + token).body);
        check("1.1.0".equals(state.get("version")), "state version 1.1.0");

        // Samples build + scan (including a bad jar).
        Map<String, Object> samples = Json.parseObject(get(server, "/api/samples?token=" + token).body);
        List<Object> sampleRobots = Json.list(samples, "robots");
        check(sampleRobots.size() == 3, "3 sample robots built");
        Path samplesDir = configDir.resolve("samples-1.1.0");
        Files.writeString(samplesDir.resolve("NotARobot.jar"), "not a jar");
        Map<String, Object> scan = Json.parseObject(post(server, "/api/scan?token=" + token,
                Map.of("dirs", List.of(samplesDir.toString()))).body);
        List<Object> scanned = Json.list(scan, "robots");
        check(scanned.size() == 4, "scan finds 3 samples + 1 bad jar");
        check(scanned.stream().anyMatch(r ->
                        String.valueOf(r).contains("error")),
                "bad jar reported with error");
        String mover = jarPath(sampleRobots, "sample.Mover");
        String shooter = jarPath(sampleRobots, "sample.Shooter");
        String paintDemo = jarPath(sampleRobots, "sample.PaintDemo");
        check(mover != null && shooter != null && paintDemo != null,
                "sample classnames in scan");

        // Replay golden fixture, plain and gzipped.
        Path golden = configDir.resolve("golden.jsonl");
        try (InputStream in = ViewerSelfTest.class
                .getResourceAsStream("/golden.jsonl")) {
            check(in != null, "golden fixture on classpath");
            Files.copy(in, golden);
        }
        String replay = get(server, "/api/replay/events?token=" + token
                + "&path=" + encode(golden.toString())).body;
        check(replay.contains("battle_started"), "replay battle_started");
        check(replay.contains("\"type\":\"paint\""), "replay paint event");
        check(replay.contains("PaintDemo ready"), "replay console event");
        check(replay.contains("debug_properties"), "replay debug props");
        check(replay.contains("viewer_stream_end"), "replay stream end");
        Path goldenGz = configDir.resolve("golden.jsonl.gz");
        try (var out = new GZIPOutputStream(Files.newOutputStream(goldenGz))) {
            Files.copy(golden, out);
        }
        check(get(server, "/api/replay/events?token=" + token
                        + "&path=" + encode(goldenGz.toString())).body
                        .contains("battle_ended"),
                "replay .gz works");
        check(get(server, "/api/replay/events?token=" + token
                        + "&path=/nope/missing.jsonl").status == 404,
                "missing replay -> 404");

        // Live battle vs sample robots, flat out, pinned seed.
        Map<String, Object> battle = Json.parseObject(post(server, "/api/battle?token=" + token,
                Map.of("robots", List.of(mover, paintDemo),
                        "rounds", 1, "width", 800, "height", 600,
                        "seed", "42", "tps", 0)).body);
        String battleId = Json.str(battle, "id", "");
        check(!battleId.isEmpty(), "live battle id");
        check("42".equals(battle.get("seed")), "pinned seed echoed");
        String live = get(server, "/api/battle/events?token=" + token
                + "&id=" + battleId).body;
        check(live.contains("battle_started"), "live battle_started");
        check(live.contains("\"type\":\"turn\""), "live turn snapshots");
        check(live.contains("battle_ended"), "live battle_ended");
        check(live.contains("\"exitCode\":0"), "live child exit 0");

        // Save recording (gz) + history recorded.
        Path saved = configDir.resolve("saved.jsonl.gz");
        check(post(server, "/api/battle/save?token=" + token,
                Map.of("id", battleId, "path", saved.toString()))
                .status == 200, "save recording ok");
        check(Files.size(saved) > 0, "saved recording non-empty");
        Map<String, Object> state2 = Json.parseObject(
                get(server, "/api/state?token=" + token).body);
        check(Json.list(state2, "history").size() >= 1, "history recorded");

        // Pause/step/speed/stop control on a paused battle.
        Map<String, Object> paused = Json.parseObject(post(server, "/api/battle?token=" + token,
                Map.of("robots", List.of(mover, shooter),
                        "rounds", 5, "seed", "7", "tps", 30,
                        "startPaused", true)).body);
        String pausedId = Json.str(paused, "id", "");
        Thread.sleep(500);
        for (Map<String, Object> control : List.of(
                Map.<String, Object>of("id", pausedId, "action", "step", "value", 5),
                Map.<String, Object>of("id", pausedId, "action", "speed", "value", 60),
                Map.<String, Object>of("id", pausedId, "action", "pause"),
                Map.<String, Object>of("id", pausedId, "action", "stop"))) {
            check(post(server, "/api/battle/control?token=" + token,
                    control).status == 200,
                    "control " + control.get("action") + " ok");
        }
        String stopped = get(server, "/api/battle/events?token=" + token
                + "&id=" + pausedId).body;
        check(stopped.contains("viewer_stream_end"),
                "stopped battle stream ends");

        // Presets + watch round-trip.
        Map<String, Object> presets = Json.parseObject(post(server, "/api/presets?token=" + token,
                Map.of("name", "test-preset",
                        "setup", Map.of("rounds", 3))).body);
        check(Json.stringify(presets).contains("test-preset"),
                "preset saved");
        Map<String, Object> watch = Json.parseObject(post(server, "/api/watch?token=" + token,
                Map.of("enabled", true, "robots", List.of(mover))).body);
        check(Boolean.TRUE.equals(watch.get("enabled")), "watch enabled");
        post(server, "/api/watch?token=" + token,
                Map.of("enabled", false, "robots", List.of()));

        // PacingControl: paused blocks, step releases, stop aborts.
        PacingControl pacing = new PacingControl(0, true);
        Thread turn = new Thread(() -> {
            try {
                pacing.onTurn(1);
            } catch (InterruptedException ignored) {
            }
        });
        turn.start();
        Thread.sleep(200);
        check(turn.isAlive(), "paused onTurn blocks");
        pacing.step(1);
        turn.join(2000);
        check(!turn.isAlive(), "step releases one turn");

        // Headless runner CLI: human mode + stream mode.
        Path recording = configDir.resolve("runner.jsonl");
        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        int code = LocalRunner.run(new String[]{
                        mover, shooter, "--rounds", "1", "--seed", "99",
                        "--tps", "0", "--recording", recording.toString()},
                new PrintStream(outBuf), new PrintStream(errBuf));
        check(code == 0, "runner exit 0, err=" + errBuf);
        check(outBuf.toString().contains("seed: 99"), "runner prints seed");
        check(Files.readString(recording).contains("battle_ended"),
                "runner recording written");

        ByteArrayOutputStream streamBuf = new ByteArrayOutputStream();
        code = LocalRunner.run(new String[]{
                        mover, paintDemo, "--rounds", "1", "--seed", "5",
                        "--tps", "0", "--stream"},
                new PrintStream(streamBuf), new PrintStream(errBuf));
        check(code == 0, "runner --stream exit 0");
        check(streamBuf.toString().contains("\"type\":\"paint\""),
                "PaintDemo paint captured in stream");
        check(LocalRunner.run(new String[]{mover},
                new PrintStream(new ByteArrayOutputStream()),
                new PrintStream(new ByteArrayOutputStream())) == 1,
                "runner usage error exit 1");
    }

    @SuppressWarnings("unchecked")
    private static String jarPath(List<Object> robots, String className) {
        for (Object robot : robots) {
            Map<String, Object> map = (Map<String, Object>) robot;
            if (className.equals(map.get("className"))) {
                return (String) map.get("path");
            }
        }
        return null;
    }

    private record Response(int status, String body) {
    }

    private static Response get(ViewerServer server, String path) {
        return call(server, "GET", path, "");
    }

    private static Response post(ViewerServer server, String path, Object body) {
        return call(server, "POST", path, Json.stringify(body));
    }

    /**
     * Drives ViewerServer.handle in-process with a fake exchange:
     * routing/auth/SSE content are exercised exactly as over HTTP,
     * without depending on loopback TCP being available wherever
     * the test runs. The real socket bind is checked in main.
     */
    private static Response call(ViewerServer server, String method,
                                 String path, String body) {
        FakeExchange exchange = new FakeExchange(method, path, body);
        server.handle(exchange);
        return new Response(exchange.status,
                exchange.responseBody.toString(StandardCharsets.UTF_8));
    }

    private static final class FakeExchange extends HttpExchange {
        private final String method;
        private final URI uri;
        private final Headers requestHeaders = new Headers();
        private final Headers responseHeaders = new Headers();
        private final ByteArrayInputStream requestBody;
        final ByteArrayOutputStream responseBody = new ByteArrayOutputStream();
        int status = -1;

        FakeExchange(String method, String path, String body) {
            this.method = method;
            this.uri = URI.create(path);
            this.requestBody = new ByteArrayInputStream(
                    body.getBytes(StandardCharsets.UTF_8));
        }

        @Override public Headers getRequestHeaders() { return requestHeaders; }
        @Override public Headers getResponseHeaders() { return responseHeaders; }
        @Override public URI getRequestURI() { return uri; }
        @Override public String getRequestMethod() { return method; }
        @Override public HttpContext getHttpContext() { return null; }
        @Override public void close() { }
        @Override public InputStream getRequestBody() { return requestBody; }
        @Override public java.io.OutputStream getResponseBody() { return responseBody; }
        @Override public void sendResponseHeaders(int status, long length) {
            this.status = status;
        }
        @Override public InetSocketAddress getRemoteAddress() {
            return new InetSocketAddress("127.0.0.1", 0);
        }
        @Override public InetSocketAddress getLocalAddress() {
            return new InetSocketAddress("127.0.0.1", 0);
        }
        @Override public String getProtocol() { return "HTTP/1.1"; }
        @Override public Object getAttribute(String name) { return null; }
        @Override public void setAttribute(String name, Object value) { }
        @Override public void setStreams(InputStream in,
                                         java.io.OutputStream out) { }
        @Override public HttpPrincipal getPrincipal() { return null; }
        @Override public int getResponseCode() { return status; }
    }

    private static String encode(String text) {
        return java.net.URLEncoder.encode(text, StandardCharsets.UTF_8);
    }

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) {
            throw new AssertionError("FAILED: " + message);
        }
        System.out.println("ok " + checks + " - " + message);
    }
}
