package lucasslf.battle_engine.test;

import java.io.PrintStream;
import robocode.AdvancedRobot;

/**
 * Regression probe for the Augur/Garm console stall: a robot
 * thread wedged mid-write holding the shared stream monitors
 * (the stock PrintStream synchronizes println on the stream and
 * its writer, so a stopped/blocked writer locked every later
 * round's printing). Round 1 spawns a thread that grabs both
 * {@code System.out}'s and {@code out}'s monitors and parks
 * forever, ignoring interrupts. Every round then prints through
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
            // Give the wedge thread time to take the monitors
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
        while (true) {
            execute();
        }
    }
}
