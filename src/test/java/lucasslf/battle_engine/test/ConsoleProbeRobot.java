package lucasslf.battle_engine.test;

import java.io.PrintStream;
import robocode.AdvancedRobot;
import robocode.RoundEndedEvent;

/**
 * Feedback item 7 probe: console output from every timing/context
 * that used to drop silently. Static-init and constructor prints
 * (via both {@code out} — null in the constructor before the fix —
 * and {@code System.out} — discarded by the output guard before
 * the fix), a stream reference captured in a field initializer,
 * prints after {@code out.close()} (which silenced the rest of
 * the battle before the fix), and a partial line at round end.
 * Run as a class robot so construction happens under the engine
 * at load and per round, as with jar robots.
 */
public class ConsoleProbeRobot extends AdvancedRobot {

    static {
        System.out.println("console-static-init");
    }

    /** Captured before the engine sets {@code out}: must still route. */
    private final PrintStream capturedOut = out;

    public ConsoleProbeRobot() {
        out.println("console-constructor-out");
        System.out.println("console-constructor-sysout");
    }

    @Override
    public void run() {
        capturedOut.println("console-captured-ref");
        out.println("console-run");
        out.close();
        out.println("console-after-close");
        while (true) {
            execute();
        }
    }

    @Override
    public void onRoundEnded(RoundEndedEvent event) {
        out.print("console-round-ended-partial");
    }
}
