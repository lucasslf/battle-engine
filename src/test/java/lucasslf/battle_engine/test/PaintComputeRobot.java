package lucasslf.battle_engine.test;

import java.awt.Graphics2D;
import robocode.AdvancedRobot;
import robocode.SkippedTurnEvent;

/**
 * GHSA-48hf-mqpq-84p2 regression robot: spins ~40 ms inside
 * onPaint every turn and draws nothing. Paint CPU used to be
 * exempt from the per-turn budget, so this got ~16x the budget
 * of free computation with 0 skipped turns; charged like
 * run()/handler CPU, it must accrue skipped turns once the
 * early-round budget multiplier expires.
 */
public class PaintComputeRobot extends AdvancedRobot {

    public static int paintCalls;
    public static int skippedTurns;
    private long precomputed;

    @Override
    public void run() {
        while (true) {
            execute();
        }
    }

    @Override
    public void onPaint(Graphics2D g) {
        paintCalls++;
        long end = System.nanoTime() + 40_000_000L;
        long x = precomputed;
        while (System.nanoTime() < end) {
            x = x * 31 + 7;
        }
        precomputed = x;
    }

    @Override
    public void onSkippedTurn(SkippedTurnEvent e) {
        skippedTurns++;
    }
}
