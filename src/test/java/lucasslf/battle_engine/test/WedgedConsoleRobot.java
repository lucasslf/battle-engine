package lucasslf.battle_engine.test;

import java.io.BufferedWriter;
import java.io.PrintStream;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import robocode.AdvancedRobot;

/**
 * Regression probe for the Augur/Garm console stall (thread dump
 * 2026-12-07): Garm round-21 held the RoutingPrintStream monitor
 * while parked acquiring its BufferedWriter's InternalLock, whose
 * owner thread was gone; rounds 22-32 then blocked on the
 * RoutingPrintStream monitor in println. The stock PrintStream
 * synchronizes println on the stream and then on its buffered
 * writer for the whole write, so one stopped writer locked every
 * later round.
 *
 * <p>Round 1 spawns a thread that grabs both {@code System.out}'s
 * and {@code out}'s monitors and parks forever, ignoring
 * interrupts — the round-21 state, minus the writer lock, which
 * the fixed streams no longer have in the path at all (every
 * entry point below, including writeBytes/flush/close, must
 * bypass both locks). A second thread wedges a real
 * BufferedWriter's InternalLock forever (blocked underlying
 * writer) to pin that a dead writer-lock owner elsewhere cannot
 * affect robot printing either. Every round then prints through
 * both streams and must still act; with the old synchronized
 * streams the round threads block in println and no line lands.
 */
public class WedgedConsoleRobot extends AdvancedRobot {

    private static boolean wedged;

    @Override
    public void run() {
        if (!wedged) {
            wedged = true;
            PrintStream sysOut = System.out;
            PrintStream robotOut = out;
            Thread wedge = new Thread(() -> {
                synchronized (sysOut) {
                    synchronized (robotOut) {
                        Object park = new Object();
                        synchronized (park) {
                            while (true) {
                                try {
                                    park.wait();
                                } catch (InterruptedException e) {
                                    // Stay wedged: simulate a writer
                                    // stopped mid-write for good.
                                }
                            }
                        }
                    }
                }
            }, "wedged-console-writer");
            wedge.setDaemon(true);
            wedge.start();
            // Wedge a BufferedWriter's InternalLock: the flush
            // blocks forever in the underlying writer while
            // holding the lock, as in the dump.
            Thread writerWedge = new Thread(() -> {
                Writer blocking = new Writer() {
                    @Override
                    public void write(char[] cbuf, int off, int len) {
                        Object park = new Object();
                        synchronized (park) {
                            while (true) {
                                try {
                                    park.wait();
                                } catch (InterruptedException e) {
                                    // Stay wedged.
                                }
                            }
                        }
                    }

                    @Override
                    public void flush() {
                    }

                    @Override
                    public void close() {
                    }
                };
                try {
                    BufferedWriter buffered =
                            new BufferedWriter(blocking, 16);
                    buffered.write("0123456789abcdef0123");
                    buffered.flush();
                } catch (Exception e) {
                    // Never reached while wedged.
                }
            }, "wedged-buffered-writer");
            writerWedge.setDaemon(true);
            writerWedge.start();
            // Give the wedge threads time to take the locks
            // before this round prints.
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        System.out.println("wedge-sysout-round");
        out.println("wedge-out-round");
        System.out.printf("wedge-printf-%d%n", 7);
        out.append("wedge-append").println();
        System.out.writeBytes(
                "wedge-writebytes\n".getBytes(StandardCharsets.UTF_8));
        try {
            out.write("wedge-write\n".getBytes(StandardCharsets.UTF_8));
        } catch (java.io.IOException e) {
            // PrintStream.write(byte[]) declares IOException;
            // the fixed stream never throws it.
        }
        System.out.flush();
        out.flush();
        while (true) {
            execute();
        }
    }
}
