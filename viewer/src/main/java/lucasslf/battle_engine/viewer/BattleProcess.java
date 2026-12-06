package lucasslf.battle_engine.viewer;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * One live battle running in a child JVM ({@link LocalRunner} in
 * stream mode). The child's recording JSON Lines are teed to a temp
 * file — that file is both the SSE source (readers tail it from any
 * offset, so a late-joining page gets the whole battle) and the
 * save-recording source. Control commands go to the child's stdin;
 * stop is a process kill, so a hung or {@code System.exit}-calling
 * robot cannot take the viewer down. Re-run always spawns a fresh
 * process, so jar bytes are reloaded from disk.
 */
final class BattleProcess {

    final String id;
    final Map<String, Object> setup;
    final long seed;
    final Path recordingFile;

    private Process process;
    private BufferedWriter controlIn;
    private final List<String> stderrTail = new CopyOnWriteArrayList<>();
    volatile boolean finished;
    volatile int exitCode = -1;
    volatile String error;

    BattleProcess(String id, Map<String, Object> setup, long seed)
            throws IOException {
        this.id = id;
        this.setup = setup;
        this.seed = seed;
        this.recordingFile = Files.createTempFile(
                "battle-viewer-", ".jsonl");
    }

    void start() throws IOException {
        List<String> command = new ArrayList<>();
        command.add(javaBinary());
        command.add("-Xmx512m");
        command.add("-cp");
        command.add(System.getProperty("java.class.path"));
        command.add(LocalRunner.class.getName());
        for (String jar : Json.stringList(setup, "robots")) {
            command.add(jar);
        }
        command.add("--stream");
        command.add("--seed");
        command.add(Long.toString(seed));
        command.add("--rounds");
        command.add(Integer.toString((int) Json.num(setup, "rounds", 10)));
        command.add("--width");
        command.add(Integer.toString((int) Json.num(setup, "width", 800)));
        command.add("--height");
        command.add(Integer.toString((int) Json.num(setup, "height", 600)));
        command.add("--tps");
        command.add(Double.toString(Json.num(setup, "tps", 30)));
        command.add("--gun-cooling");
        command.add(Double.toString(Json.num(setup, "gunCooling", 0.1)));
        command.add("--inactivity");
        command.add(Long.toString(Json.lng(setup, "inactivity", 450)));
        if (Json.bool(setup, "generousCpu", false)) {
            command.add("--cpu-budget");
            command.add("1000");
        }
        if (Json.bool(setup, "startPaused", false)) {
            command.add("--paused");
        }

        ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectErrorStream(false);
        process = builder.start();
        controlIn = new BufferedWriter(new OutputStreamWriter(
                process.getOutputStream(), StandardCharsets.UTF_8));

        Thread stdoutPump = new Thread(this::pumpStdout, "battle-stdout-" + id);
        stdoutPump.setDaemon(true);
        stdoutPump.start();
        Thread stderrPump = new Thread(this::pumpStderr, "battle-stderr-" + id);
        stderrPump.setDaemon(true);
        stderrPump.start();
        Thread waiter = new Thread(() -> {
            try {
                exitCode = process.waitFor();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            finished = true;
        }, "battle-wait-" + id);
        waiter.setDaemon(true);
        waiter.start();
    }

    private void pumpStdout() {
        try (BufferedReader in = new BufferedReader(new InputStreamReader(
                process.getInputStream(), StandardCharsets.UTF_8));
             BufferedWriter file = Files.newBufferedWriter(recordingFile,
                     StandardCharsets.UTF_8)) {
            String line;
            while ((line = in.readLine()) != null) {
                file.write(line);
                file.write('\n');
                file.flush();
            }
        } catch (IOException e) {
            error = "recording stream failed: " + e.getMessage();
        }
    }

    private void pumpStderr() {
        try (BufferedReader in = new BufferedReader(new InputStreamReader(
                process.getErrorStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = in.readLine()) != null) {
                stderrTail.add(line);
                while (stderrTail.size() > 100) {
                    stderrTail.remove(0);
                }
            }
        } catch (IOException ignored) {
            // Process died; exit code + tail carry the story.
        }
    }

    /** Sends one control line to the child; no-op once finished. */
    synchronized void control(String command) {
        if (finished || controlIn == null) {
            return;
        }
        try {
            controlIn.write(command);
            controlIn.write('\n');
            controlIn.flush();
        } catch (IOException ignored) {
            // Child already gone; waiter will mark finished.
        }
    }

    void stop() {
        control("stop");
        if (process != null && process.isAlive()) {
            process.destroy();
            Thread killer = new Thread(() -> {
                try {
                    if (!process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) {
                        process.destroyForcibly();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }, "battle-kill-" + id);
            killer.setDaemon(true);
            killer.start();
        }
    }

    List<String> stderrTail() {
        return new ArrayList<>(stderrTail);
    }

    private static String javaBinary() {
        String javaHome = System.getProperty("java.home");
        Path bin = Path.of(javaHome, "bin",
                System.getProperty("os.name", "").toLowerCase().contains("win")
                        ? "java.exe" : "java");
        return Files.isExecutable(bin) ? bin.toString() : "java";
    }
}
