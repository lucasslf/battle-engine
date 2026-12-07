package robocode;

import java.io.PrintStream;
import robocode.robotinterfaces.IBasicRobot;
import robocode.robotinterfaces.peer.IBasicRobotPeer;

/**
 * Root of every robot class. The engine injects the peer (the
 * engine-side half of the robot API) before the robot thread starts;
 * every robot method delegates to it. Robot jars compiled against
 * Robocode link against this class and its subclasses — the method
 * signatures here must stay identical to Robocode 1.9.3.9's.
 */
public abstract class _RobotBase implements IBasicRobot, Runnable {

    IBasicRobotPeer peer;

    /**
     * Robot output stream. Defaults to {@code System.out} so it is
     * never null in a constructor or field initializer — the engine
     * loads robots with its output guard installed, so during
     * load/per-round re-instantiation {@code System.out} is the
     * guard's routing stream and constructor output is buffered
     * into this robot's console capture. The engine replaces it
     * with the bounded console capture before {@code run()}.
     * A reference captured in a constructor keeps routing to the
     * same capture.
     */
    public PrintStream out = System.out;

    _RobotBase() {
    }

    @Override
    public final void setOut(PrintStream out) {
        this.out = out;
    }

    @Override
    public final void setPeer(IBasicRobotPeer peer) {
        this.peer = peer;
    }

    static void uninitializedException() {
        throw new robocode.exception.RobotException(
                "You cannot call the getX(), getY(), ... methods before your run() method is called, or you are using a Robot object that is not the robot object, but a robot object that you have created yourself.");
    }
}
