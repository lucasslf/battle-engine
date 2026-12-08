package lucasslf.battle_engine.test;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import robocode.AdvancedRobot;

/**
 * Feedback item 6 probe: first paints well after the early-round
 * CPU-budget multiplier expires (turn 20), from run() — where
 * paint CPU is charged (onPaint included). In a cold JVM the
 * one-time AWT/font initialization inside this first
 * getGraphics()/drawString used to cost dozens of skipped turns;
 * the engine warm-up at battle start must absorb it instead.
 * Run via {@link GraphicsWarmupProbe} in a fresh child JVM, the
 * only place the cold-start cost exists.
 */
public class LatePaintRobot extends AdvancedRobot {

    @Override
    public void run() {
        for (int i = 0; i < 20; i++) {
            execute();
        }
        Graphics2D g = getGraphics();
        g.setColor(Color.RED);
        g.fillRect(0, 0, 10, 10);
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
        g.drawString("late-paint", 1, 1);
        g.getFontMetrics();
        g.dispose();
        out.println("late-paint-done");
        while (true) {
            execute();
        }
    }
}
