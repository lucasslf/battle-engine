package lucasslf.battle_engine.test;

import java.io.File;
import java.io.OutputStream;
import robocode.AdvancedRobot;
import robocode.RobocodeFileOutputStream;
import robocode.RobocodeFileWriter;

/**
 * GHSA-pf49-4j7p-xvx9 regression robot: derives the opponent's
 * data directory as a sibling of its own and tries to write into
 * it through RobocodeFileOutputStream and RobocodeFileWriter,
 * and to rebind its own registration to that directory. All
 * three must be denied; writing its own directory must still
 * work.
 */
public class DataDirIntruderRobot extends AdvancedRobot {

    public static boolean ownWriteOk;
    public static boolean opponentStreamDenied;
    public static boolean opponentWriterDenied;
    public static boolean registerDenied;

    @Override
    public void run() {
        // Let the victim create/register its directory first.
        for (int i = 0; i < 5; i++) {
            execute();
        }
        File own = getDataDirectory();
        File victimDir = new File(own.getParentFile(), "Victim");
        try (OutputStream out = new RobocodeFileOutputStream(
                new File(own, "own.bin"))) {
            out.write(1);
            ownWriteOk = true;
        } catch (Exception e) {
            ownWriteOk = false;
        }
        try (OutputStream out = new RobocodeFileOutputStream(
                new File(victimDir, "pwned.bin"))) {
            out.write(1);
            opponentStreamDenied = false;
        } catch (SecurityException e) {
            opponentStreamDenied = true;
        } catch (Exception e) {
            opponentStreamDenied = false;
        }
        try (RobocodeFileWriter writer = new RobocodeFileWriter(
                new File(victimDir, "pwned.txt"))) {
            writer.write("pwned");
            opponentWriterDenied = false;
        } catch (SecurityException e) {
            opponentWriterDenied = true;
        } catch (Exception e) {
            opponentWriterDenied = false;
        }
        try {
            RobocodeFileOutputStream.registerDataDirectory(
                    victimDir, Thread.currentThread().getThreadGroup());
            registerDenied = false;
        } catch (SecurityException e) {
            registerDenied = true;
        }
        while (true) {
            execute();
        }
    }
}
