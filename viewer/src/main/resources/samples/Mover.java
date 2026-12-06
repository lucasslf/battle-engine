package sample;

import java.awt.Color;
import robocode.AdvancedRobot;
import robocode.HitWallEvent;
import robocode.ScannedRobotEvent;

/** Sample: drives around the arena, turning when it sees someone. */
public class Mover extends AdvancedRobot {
    private int direction = 1;

    @Override
    public void run() {
        setColors(Color.BLUE, Color.CYAN, Color.WHITE);
        out.println("Mover ready");
        setDebugProperty("mode", "driving");
        while (true) {
            setTurnRadarRight(360);
            setAhead(150 * direction);
            setTurnRight(45);
            execute();
        }
    }

    @Override
    public void onScannedRobot(ScannedRobotEvent e) {
        setDebugProperty("lastScan", e.getName() + " @ " + (int) e.getDistance());
    }

    @Override
    public void onHitWall(HitWallEvent e) {
        direction = -direction;
    }
}
