package sample;

import java.awt.Color;
import robocode.AdvancedRobot;
import robocode.ScannedRobotEvent;
import robocode.util.Utils;

/** Sample: radar lock + simple linear-ish gun, small strafing. */
public class Shooter extends AdvancedRobot {
    private int strafe = 1;

    @Override
    public void run() {
        setColors(Color.RED, Color.ORANGE, Color.YELLOW);
        out.println("Shooter ready");
        setAdjustRadarForGunTurn(true);
        setAdjustGunForRobotTurn(true);
        while (true) {
            setTurnRadarRight(360);
            execute();
        }
    }

    @Override
    public void onScannedRobot(ScannedRobotEvent e) {
        double absoluteBearing = getHeadingRadians() + e.getBearingRadians();
        // Radar lock: overshoot slightly so the next scan comes fast.
        setTurnRadarRightRadians(Utils.normalRelativeAngle(
                absoluteBearing - getRadarHeadingRadians()) * 1.9);
        setTurnGunRightRadians(Utils.normalRelativeAngle(
                absoluteBearing - getGunHeadingRadians()));
        setDebugProperty("target", e.getName());
        setDebugProperty("distance", String.valueOf((int) e.getDistance()));
        if (getGunHeat() == 0 && e.getDistance() < 500) {
            setFire(Math.min(2.5, 400 / e.getDistance()));
        }
        if (getTime() % 40 == 0) {
            strafe = -strafe;
            setAhead(80 * strafe);
        }
    }
}
