package lucasslf.battle_engine.viewer;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintStream;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;
import lucasslf.battle_engine.BattleConfig;
import lucasslf.battle_engine.BattleEngine;
import lucasslf.battle_engine.BattleResult;
import lucasslf.battle_engine.RobotSpec;
import lucasslf.battle_engine.recording.RecordingWriter;

/**
 * Friendly local battle runner: the child process the viewer spawns
 * for live battles, and a usable headless CLI on its own.
 *
 * <pre>
 * java -jar battle-viewer.jar runner robotA.jar robotB.jar [more jars...]
 *     [--rounds N] [--width N] [--height N] [--seed N] [--tps N]
 *     [--gun-cooling X] [--inactivity N] [--cpu-budget MS]
 *     [--recording out.jsonl[.gz]] [--stream] [--paused]
 * </pre>
 *
 * <p>Unlike the production {@code DemoBattle}, the seed is not
 * secret locally: it is accepted on argv, printed, and pinnable so a
 * debugging battle is reproducible. With {@code --stream} the
 * recording JSON Lines go to stdout (that is how the viewer relays
 * them to the page); otherwise stdout carries the result table and
 * the recording goes to {@code --recording} if given.
 *
 * <p>Control commands are read from stdin, one per line:
 * {@code pause}, {@code resume} (or {@code play}), {@code step [n]},
 * {@code speed <tps>} (0 = flat out), {@code stop}. Robots are the
 * user's own code on their own machine, so there is no sandboxing
 * beyond this process boundary; a robot reading {@code System.in}
 * itself would compete with the control reader.
 */
public final class LocalRunner {

    private LocalRunner() {
    }

    public static void main(String[] args) {
        int code = run(args, System.out, System.err);
        System.out.flush();
        System.err.flush();
        // Explicit exit: a non-daemon thread a robot started must
        // not hang a finished battle (same reason as DemoBattle).
        System.exit(code);
    }

    /** Returns a process exit code: 0 ok, 1 usage, 2 battle error, 3 stopped. */
    static int run(String[] args, PrintStream out, PrintStream err) {
        List<Path> jars = new ArrayList<>();
        BattleConfig.Builder config = BattleConfig.builder();
        long seed = new SecureRandom().nextLong();
        boolean seedPinned = false;
        double tps = 30;
        boolean stream = false;
        boolean startPaused = false;
        Path recordingPath = null;

        try {
            for (int i = 0; i < args.length; i++) {
                String arg = args[i];
                switch (arg) {
                    case "--rounds" -> config.rounds(
                            Integer.parseInt(next(args, ++i, arg)));
                    case "--width" -> config.battlefieldWidth(
                            Integer.parseInt(next(args, ++i, arg)));
                    case "--height" -> config.battlefieldHeight(
                            Integer.parseInt(next(args, ++i, arg)));
                    case "--seed" -> {
                        seed = Long.parseLong(next(args, ++i, arg));
                        seedPinned = true;
                    }
                    case "--tps" -> tps = Double.parseDouble(next(args, ++i, arg));
                    case "--gun-cooling" -> config.gunCoolingRate(
                            Double.parseDouble(next(args, ++i, arg)));
                    case "--inactivity" -> config.inactivityTime(
                            Long.parseLong(next(args, ++i, arg)));
                    case "--cpu-budget" -> config.maxTurnWaitMillis(
                            Integer.parseInt(next(args, ++i, arg)));
                    case "--recording" -> recordingPath = Path.of(next(args, ++i, arg));
                    case "--stream" -> stream = true;
                    case "--paused" -> startPaused = true;
                    case "--help", "-h" -> {
                        err.println(usage());
                        return 0;
                    }
                    default -> {
                        if (arg.startsWith("--")) {
                            throw new IllegalArgumentException("unknown option: " + arg);
                        }
                        jars.add(Path.of(arg));
                    }
                }
            }
            if (jars.size() < 2) {
                throw new IllegalArgumentException(
                        "need at least 2 robot jars (melee: pass more)");
            }
            for (Path jar : jars) {
                if (!Files.isRegularFile(jar)) {
                    throw new IllegalArgumentException("robot jar not found: " + jar);
                }
            }
            if (tps < 0) {
                throw new IllegalArgumentException("--tps must be >= 0 (0 = flat out)");
            }
        } catch (IllegalArgumentException e) {
            err.println(usage());
            err.println("error: " + e.getMessage());
            return 1;
        }

        config.seed(seed);
        PacingControl control = new PacingControl(tps, startPaused);
        Thread controlReader = startControlReader(control, err);

        // Recording sink: stdout in stream mode, else the file (or
        // discarded). A --recording file alongside --stream tees.
        List<Writer> sinks = new ArrayList<>();
        try {
            if (stream) {
                sinks.add(new BufferedWriter(
                        new OutputStreamWriter(out, StandardCharsets.UTF_8)));
            }
            if (recordingPath != null) {
                OutputStream fileOut = Files.newOutputStream(recordingPath);
                if (recordingPath.getFileName().toString().endsWith(".gz")) {
                    fileOut = new GZIPOutputStream(fileOut);
                }
                sinks.add(new BufferedWriter(
                        new OutputStreamWriter(fileOut, StandardCharsets.UTF_8),
                        64 * 1024));
            }
        } catch (IOException e) {
            err.println("error: cannot open recording: " + e.getMessage());
            return 1;
        }

        RecordingWriter recording = new TeeRecordingWriter(sinks, stream);
        List<RobotSpec> specs = new ArrayList<>();
        for (Path jar : jars) {
            specs.add(RobotSpec.fromJar(jar));
        }
        err.println("battle-viewer runner: seed=" + seed
                + (seedPinned ? " (pinned)" : " (fresh)")
                + " robots=" + jars.size() + " tps=" + (tps == 0 ? "flat" : tps));
        try {
            BattleEngine engine = new BattleEngine(
                    UUID.randomUUID(), config.build(), recording, control);
            List<BattleResult> results = engine.runBattle(specs);
            recording.close();
            if (!stream) {
                out.println("seed: " + seed);
                for (BattleResult r : results) {
                    out.printf("%-40s score=%-6d survival=%-5d bullet=%-5d ram=%-5d firsts=%d%n",
                            r.robotName(), r.score(), r.survival(),
                            r.bulletDamage(), r.ramDamageTimes2() / 2, r.firsts());
                }
            }
            return 0;
        } catch (Exception e) {
            try {
                recording.close();
            } catch (IOException ignored) {
                // Already failing; keep the original error.
            }
            if (isStopped(e)) {
                err.println("battle stopped");
                return 3;
            }
            err.println("battle failed: " + e);
            e.printStackTrace(err);
            return 2;
        } finally {
            controlReader.interrupt();
        }
    }

    private static boolean isStopped(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof InterruptedException) {
                return true;
            }
        }
        return false;
    }

    private static Thread startControlReader(PacingControl control, PrintStream err) {
        Thread reader = new Thread(() -> {
            try (BufferedReader in = new BufferedReader(
                    new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = in.readLine()) != null) {
                    String[] parts = line.trim().split("\\s+");
                    if (parts.length == 0 || parts[0].isEmpty()) {
                        continue;
                    }
                    switch (parts[0].toLowerCase()) {
                        case "pause" -> control.pause();
                        case "resume", "play" -> control.resume();
                        case "step" -> control.step(parts.length > 1
                                ? parseLong(parts[1], 1) : 1);
                        case "speed", "tps" -> {
                            if (parts.length > 1) {
                                control.setTps(parseDouble(parts[1], 30));
                            }
                        }
                        case "stop", "quit" -> control.stop();
                        default -> err.println(
                                "unknown control command: " + parts[0]);
                    }
                }
            } catch (IOException ignored) {
                // stdin closed (viewer gone): battle runs on; the
                // viewer kills the process if it wants it dead.
            }
        }, "battle-viewer-control");
        reader.setDaemon(true);
        reader.start();
        return reader;
    }

    private static long parseLong(String text, long fallback) {
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static double parseDouble(String text, double fallback) {
        try {
            return Double.parseDouble(text);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String next(String[] args, int i, String option) {
        if (i >= args.length) {
            throw new IllegalArgumentException(option + " needs a value");
        }
        return args[i];
    }

    static String usage() {
        return "usage: runner <robot.jar> <robot.jar> [more jars...]\n"
                + "  [--rounds N] [--width N] [--height N] [--seed N] [--tps N]\n"
                + "  [--gun-cooling X] [--inactivity N] [--cpu-budget MS]\n"
                + "  [--recording out.jsonl[.gz]] [--stream] [--paused]\n"
                + "stdin control: pause | resume | step [n] | speed <tps> | stop\n"
                + "warning: only run robot jars you trust -- local battles "
                + "are not sandboxed and a jar runs with your file access";
    }

    /**
     * Writes each event line to every sink, flushing after each
     * event in stream mode so the page sees turns live (a local
     * battle at viewer speeds is not a throughput problem).
     */
    private static final class TeeRecordingWriter implements RecordingWriter {
        private final List<Writer> sinks;
        private final boolean flushEach;
        private final java.util.concurrent.locks.ReentrantLock lock =
                new java.util.concurrent.locks.ReentrantLock();

        TeeRecordingWriter(List<Writer> sinks, boolean flushEach) {
            this.sinks = sinks;
            this.flushEach = flushEach;
        }

        @Override
        public void writeEvent(String json) throws IOException {
            lock.lock();
            try {
                writeLocked(json);
            } finally {
                lock.unlock();
            }
        }

        @Override
        public boolean tryWriteEvent(String json) throws IOException {
            // Console events from robot threads: drop rather
            // than block behind a wedged sink flush.
            if (!lock.tryLock()) {
                return false;
            }
            try {
                writeLocked(json);
                return true;
            } finally {
                lock.unlock();
            }
        }

        private void writeLocked(String json) throws IOException {
            for (Writer sink : sinks) {
                sink.write(json);
                sink.write('\n');
                if (flushEach) {
                    sink.flush();
                }
            }
        }

        @Override
        public void close() throws IOException {
            lock.lock();
            try {
                closeLocked();
            } finally {
                lock.unlock();
            }
        }

        private void closeLocked() throws IOException {
            IOException failure = null;
            for (Writer sink : sinks) {
                try {
                    // Closing the stdout sink is fine: stream mode
                    // prints nothing after the recording, and main
                    // exits explicitly.
                    sink.close();
                } catch (IOException e) {
                    failure = e;
                }
            }
            if (failure != null) {
                throw failure;
            }
        }

    }
}
