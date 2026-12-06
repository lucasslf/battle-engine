package sample;

import java.awt.Color;
import java.awt.Graphics2D;
import robocode.AdvancedRobot;
import robocode.ScannedRobotEvent;

/**
 * Sample: demonstrates onPaint debug drawing, console output, and
 * debug properties — toggle its paint in the viewer to see the
 * scan circle, target line, and label.
 */
public class PaintDemo extends AdvancedRobot {
    private double targetX = -1;
    private double targetY = -1;
    private long lastScanTime = -100;

    @Override
    public void run() {
        setColors(Color.GREEN, Color.MAGENTA, Color.GREEN,
                Color.MAGENTA, Color.GREEN);
        out.println("PaintDemo ready — watch my paint layer");
        while (true) {
            setTurnRadarRight(360);
            setAhead(60);
            setTurnLeft(30);
            execute();
        }
    }

    @Override
    public void onScannedRobot(ScannedRobotEvent e) {
        double angle = Math.toRadians(getHeading() + e.getBearing());
        targetX = getX() + Math.sin(angle) * e.getDistance();
        targetY = getY() + Math.cos(angle) * e.getDistance();
        lastScanTime = getTime();
        setDebugProperty("target", e.getName());
        setDebugProperty("targetEnergy",
                String.valueOf((int) e.getEnergy()));
        out.println("scanned " + e.getName() + " at "
                + (int) e.getDistance() + "px");
    }

    @Override
    public void onPaint(Graphics2D g) {
        // Scan-range circle around the robot.
        g.setColor(new Color(0, 255, 0, 90));
        g.drawOval((int) getX() - 200, (int) getY() - 200, 400, 400);
        g.setColor(Color.WHITE);
        g.drawString("PaintDemo e=" + (int) getEnergy(),
                (int) getX() + 24, (int) getY() + 24);
        // Line to the last scanned target, fading with age.
        if (targetX >= 0 && getTime() - lastScanTime < 30) {
            g.setColor(Color.MAGENTA);
            g.drawLine((int) getX(), (int) getY(),
                    (int) targetX, (int) targetY);
            g.drawOval((int) targetX - 20, (int) targetY - 20, 40, 40);
        }
    }
}
