package lucasslf.battle_engine.test;

import java.io.StringWriter;
import java.util.List;
import java.util.UUID;
import lucasslf.battle_engine.BattleConfig;
import lucasslf.battle_engine.BattleEngine;
import lucasslf.battle_engine.RobotSpec;
import lucasslf.battle_engine.recording.JsonLinesRecordingWriter;

/**
 * Child-JVM harness for the graphics warm-up regression check
 * (feedback item 6): runs one cold battle whose painter first
 * paints at turn 20 and prints
 * {@code skipped=<n> paint=<bool> console=<bool>} for the parent
 * self-test to assert on. A fresh JVM is required — in the
 * self-test JVM AWT is already warm and the bug cannot recur.
 */
public final class GraphicsWarmupProbe {

    private GraphicsWarmupProbe() {
    }

    public static void main(String[] args) throws Exception {
        StringWriter out = new StringWriter();
        BattleConfig config = BattleConfig.builder().seed(5).rounds(1)
                .maxTurnsPerRound(60).build();
        try (JsonLinesRecordingWriter recording =
                new JsonLinesRecordingWriter(out)) {
            new BattleEngine(
                    UUID.fromString(
                            "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbb3"),
                    config, recording)
                    .runBattle(List.of(
                            RobotSpec.fromClass(LatePaintRobot.class),
                            RobotSpec.fromInstance(new NoOpRobot())));
        }
        String recording = out.toString();
        long skipped = recording.lines()
                .filter(line -> line.contains("\"type\":\"skipped_turn\""))
                .count();
        System.out.println("skipped=" + skipped
                + " paint=" + recording.contains("late-paint")
                + " console=" + recording.contains("late-paint-done"));
    }
}
