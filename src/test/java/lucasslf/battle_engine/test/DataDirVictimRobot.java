package lucasslf.battle_engine.test;

import java.io.File;
import robocode.AdvancedRobot;

/**
 * GHSA-pf49-4j7p-xvx9 regression robot: creates (and registers)
 * its own data directory immediately, so the intruder's sibling
 * path derivation targets a real, registered directory.
 */
public class DataDirVictimRobot extends AdvancedRobot {

    public static String dataDirectory;

    @Override
    public void run() {
        File dir = getDataDirectory();
        dataDirectory = dir.getAbsolutePath();
        while (true) {
            execute();
        }
    }
}
