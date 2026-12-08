package lucasslf.battle_engine;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Reserves the real {@code System.out}/{@code System.err} for the
 * engine while robot code runs (issue #149).
 *
 * <p>Before this guard, a robot shared the sandbox JVM's stdout
 * with the engine: printing a fake {@code BattleResult} line,
 * closing {@code System.out}, or flooding either stream made the
 * supervisor's output unparseable and forced a double forfeit —
 * APS denial against every opponent at no extra cost to the
 * griefer. Worse, printing {@code cannot instantiate robot
 * <opponent>} to stderr forged the supervisor's attribution
 * evidence and could forfeit the opponent. The scanner allows
 * {@code System.out}/{@code System.err} printing (legit bots log),
 * so the fix is routing, not banning:
 *
 * <ul>
 *   <li>The real streams are saved and replaced with routing
 *       streams before any robot code runs. The engine prints
 *       results and fault markers to the saved streams directly
 *       ({@link DemoBattle}) or from an engine thread with no robot
 *       context (below).</li>
 *   <li>Writes from a robot's thread group go to that robot's
 *       bounded console capture (the same sink as {@code robot.out}),
 *       capped per robot per stream; excess is discarded. A fake
 *       result line lands in the recording as console text, never
 *       on the supervisor's stdout.</li>
 *   <li>Writes from an engine thread while it is executing one
 *       robot's load/constructor code (a {@link #context} is set)
 *       are buffered per robot, capped, and flushed by the engine
 *       into that robot's console capture after
 *       {@code round_started} (load output into round 1,
 *       per-round re-instantiation output into its round):
 *       console events before those markers would invalidate the
 *       recording, but discarding
 *       constructor/static-init output silently dropped the
 *       debug lines agents print while setting up (feedback
 *       item 7 — {@code robot.out} also defaults to the routing
 *       {@code System.out} in the constructor, so both channels
 *       land here).</li>
 *   <li>Writes from any other thread (common pool, finalizer,
 *       stray spawned threads outside a robot group) are discarded.</li>
 *   <li>The routing streams cannot be closed: {@code close()} is a
 *       no-op, including through a wrapping {@code PrintStream}, so
 *       {@code System.out.close()} cannot suppress engine output.</li>
 *   <li>The routing streams never synchronize on themselves or an
 *       internal writer ({@link NonBlockingPrintStream}) and every
 *       sink is bounded/non-blocking, so a robot thread wedged
 *       mid-write cannot lock console routing for later rounds.</li>
 * </ul>
 *
 * <p>Context markers: when installed by {@link DemoBattle} (the
 * sandbox entry point, {@code emitMarkers}), entering/leaving a
 * robot context writes a {@code ROBOT_CONTEXT index=<i>} /
 * {@code index=-1} line to the real stderr. If the sandbox then
 * times out, OOMs, or crashes while the engine thread is inside
 * that robot's static initializer or constructor, the last marker
 * names the culprit and the supervisor forfeits it alone instead
 * of both robots. Markers are not emitted for in-process battles,
 * where the {@link RobotFaultException} itself carries the index
 * and marker lines would only spam the service log.
 *
 * <p>One guard per JVM, reference-counted: {@link DemoBattle}
 * installs it for the process lifetime; {@link BattleEngine}
 * installs it for one battle and restores the real streams after
 * (in-process dev/test mode). Concurrent in-process battles share
 * the guard — {@code System.out} is JVM-global either way.
 */
final class RobotOutputGuard implements AutoCloseable {

    /** Structured stderr context marker parsed by the supervisor. */
    static final String CONTEXT_MARKER = "ROBOT_CONTEXT";

    /**
     * Per-robot, per-stream cap on routed bytes. The console
     * capture itself records at most 32k chars per battle; this
     * bounds the processing cost of a flooding robot (discarded
     * bytes still cost the writer a call, charged to its CPU
     * budget on its own thread).
     */
    static final long MAX_ROUTED_BYTES_PER_ROBOT = 128L * 1024;

    /**
     * Cap on buffered constructor/static-init bytes per robot.
     * The console capture records at most 32,768 chars per robot
     * per battle, so buffering more than this can never surface;
     * excess is dropped, as with routed output over its cap.
     */
    static final int MAX_BUFFERED_CONTEXT_BYTES = 64 * 1024;

    private static RobotOutputGuard installed;
    private static int references;

    final PrintStream realOut;
    final PrintStream realErr;
    private final PrintStream routingOut;
    private final PrintStream routingErr;
    private final boolean emitMarkers;

    /** Threads allowed to reach the real streams (engine threads). */
    private final Set<Thread> engineThreads = ConcurrentHashMap.newKeySet();
    /** Robot hosts by thread group, for console routing. */
    private final Map<ThreadGroup, RobotHost> hostsByGroup =
            new ConcurrentHashMap<>();
    /** Routed-byte counters, keyed by stream kind + robot index. */
    private final Map<String, AtomicLong> routedBytes =
            new ConcurrentHashMap<>();
    /** Robot index whose code this engine thread is executing. */
    private final ThreadLocal<Integer> context = new ThreadLocal<>();
    /**
     * Buffered load/reset-context output, by robot index.
     * Lock-free queue of chunks: a writer wedged mid-write must
     * never hold a lock later rounds queue behind.
     */
    private final Map<Integer, ContextBuffer> contextBuffers =
            new ConcurrentHashMap<>();

    private RobotOutputGuard(boolean emitMarkers) {
        this.realOut = System.out;
        this.realErr = System.err;
        this.emitMarkers = emitMarkers;
        this.routingOut = new NonBlockingPrintStream(
                new RoutingOutputStream(true, realOut));
        this.routingErr = new NonBlockingPrintStream(
                new RoutingOutputStream(false, realErr));
    }

    /**
     * Installs the guard (or shares the installed one) and marks
     * the calling thread as an engine thread. {@code emitMarkers}
     * sticks if any installer asks for it: the sandbox entry point
     * installs first, before the engine.
     */
    static synchronized RobotOutputGuard install(boolean emitMarkers) {
        if (installed == null) {
            installed = new RobotOutputGuard(emitMarkers);
            System.setOut(installed.routingOut);
            System.setErr(installed.routingErr);
        }
        // Marker policy is the first installer's: DemoBattle
        // installs with markers before the engine shares the guard.
        references++;
        installed.engineThreads.add(Thread.currentThread());
        return installed;
    }

    /** The installed guard, or null (engine diagnostics fallback). */
    static synchronized RobotOutputGuard current() {
        return installed;
    }

    @Override
    public void close() {
        synchronized (RobotOutputGuard.class) {
            engineThreads.remove(Thread.currentThread());
            if (--references > 0 || installed != this) {
                return;
            }
            installed = null;
            // Restore only if nobody replaced the streams since:
            // a robot cannot (setOut/setErr are scanner-denied),
            // but a host application might have.
            if (System.out == routingOut) {
                System.setOut(realOut);
            }
            if (System.err == routingErr) {
                System.setErr(realErr);
            }
        }
    }

    void register(RobotHost host) {
        hostsByGroup.put(host.threadGroup, host);
    }

    void unregister(RobotHost host) {
        hostsByGroup.remove(host.threadGroup, host);
    }

    /**
     * Drops any buffered context output for {@code robotIndex}
     * (stale bytes from an aborted battle must not surface in the
     * next battle sharing this guard under the same index).
     */
    void clearBuffered(int robotIndex) {
        contextBuffers.remove(robotIndex);
    }

    /**
     * Returns and clears the buffered load/reset-context output
     * for {@code robotIndex} (empty when the robot printed
     * nothing while constructing). The engine writes the bytes
     * into the robot's console capture once the recording can
     * legally carry console events.
     */
    byte[] drainBuffered(int robotIndex) {
        ContextBuffer buffer = contextBuffers.remove(robotIndex);
        return buffer == null ? new byte[0] : buffer.drain();
    }

    /**
     * Runs {@code body} (one robot's load/constructor code on an
     * engine thread) with output routed away from the real streams
     * and, in the sandbox, context markers around it. The clear
     * marker is emitted only on success: load/reset failures are
     * fatal to the battle, and leaving the enter marker last lets
     * the supervisor attribute even when the failure is an OOM
     * severe enough that wrapping/printing the fault marker fails.
     * A hang or hard JVM death inside the body likewise leaves the
     * enter marker naming the culprit.
     */
    <T> T inRobotContext(int robotIndex, String phase,
                         ContextBody<T> body) throws Exception {
        Integer previous = context.get();
        context.set(robotIndex);
        marker(robotIndex, phase);
        boolean success = false;
        try {
            T result = body.run();
            success = true;
            return result;
        } finally {
            if (previous == null) {
                context.remove();
            } else {
                context.set(previous);
            }
            if (success) {
                marker(previous == null ? -1 : previous, "engine");
            }
        }
    }

    @FunctionalInterface
    interface ContextBody<T> {
        T run() throws Exception;
    }

    private void marker(int robotIndex, String phase) {
        if (emitMarkers) {
            realErr.println(CONTEXT_MARKER + " index=" + robotIndex
                    + " phase=" + phase);
            realErr.flush();
        }
    }

    /** True when {@code bytes} more routed bytes fit the cap. */
    private boolean withinCap(boolean out, int robotIndex, int bytes) {
        AtomicLong total = routedBytes.computeIfAbsent(
                (out ? "out:" : "err:") + robotIndex,
                key -> new AtomicLong());
        return total.addAndGet(bytes) <= MAX_ROUTED_BYTES_PER_ROBOT;
    }

    /** Bounded lock-free chunk queue for context output. */
    private static final class ContextBuffer {
        private final ConcurrentLinkedQueue<byte[]> chunks =
                new ConcurrentLinkedQueue<>();
        private final AtomicInteger size = new AtomicInteger();

        void offer(byte[] bytes, int off, int len) {
            // Reserve room first; excess is dropped, never queued
            // behind a lock another writer may wedge holding.
            int reserved;
            int current;
            do {
                current = size.get();
                reserved = Math.min(len,
                        MAX_BUFFERED_CONTEXT_BYTES - current);
                if (reserved <= 0) {
                    return;
                }
            } while (!size.compareAndSet(current, current + reserved));
            byte[] chunk = new byte[reserved];
            System.arraycopy(bytes, off, chunk, 0, reserved);
            chunks.add(chunk);
        }

        byte[] drain() {
            byte[] all = new byte[size.get()];
            int pos = 0;
            byte[] chunk;
            while ((chunk = chunks.poll()) != null) {
                int n = Math.min(chunk.length, all.length - pos);
                System.arraycopy(chunk, 0, all, pos, n);
                pos += n;
            }
            return pos == all.length ? all
                    : java.util.Arrays.copyOf(all, pos);
        }
    }

    private final class RoutingOutputStream extends OutputStream {
        private final boolean out;
        private final PrintStream real;

        RoutingOutputStream(boolean out, PrintStream real) {
            this.out = out;
            this.real = real;
        }

        @Override
        public void write(int b) throws IOException {
            write(new byte[] {(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] bytes, int off, int len)
                throws IOException {
            Thread current = Thread.currentThread();
            Integer contextIndex = context.get();
            if (contextIndex != null) {
                // Engine thread inside one robot's load/constructor:
                // buffer for the console capture (flushed after
                // round_started), capped like all
                // routed output. Never the real streams.
                if (withinCap(out, contextIndex, len)) {
                    contextBuffers
                            .computeIfAbsent(contextIndex,
                                    key -> new ContextBuffer())
                            .offer(bytes, off, len);
                }
                return;
            }
            if (engineThreads.contains(current)) {
                real.write(bytes, off, len);
                return;
            }
            RobotHost host = hostsByGroup.get(current.getThreadGroup());
            if (host != null && withinCap(out, host.index, len)) {
                host.consoleOut().write(bytes, off, len);
            }
            // Other threads, and over-cap robot output: discarded.
        }

        @Override
        public void flush() {
            // Engine-thread flushes reach the real stream through
            // write(); console capture is line-buffered itself.
            if (engineThreads.contains(Thread.currentThread())
                    && context.get() == null) {
                real.flush();
            }
        }

        @Override
        public void close() {
            // No-op, including via a wrapping PrintStream.
        }
    }
}
