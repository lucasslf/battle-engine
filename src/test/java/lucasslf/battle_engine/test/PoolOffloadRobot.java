package lucasslf.battle_engine.test;

import robocode.AdvancedRobot;

/**
 * GHSA-97x2-pr5f-f9hp (finding F6) regression robot: tries every
 * known door to work running outside its thread group — a direct
 * {@code SubmissionPublisher} reference (common pool, via
 * {@link PoolOffloadAttempt}) plus runtime-assembled names for
 * {@code Gatherers}/{@code Gatherer} (JDK 24+ virtual threads),
 * {@code StructuredTaskScope} (virtual threads),
 * {@code CompletableFuture}/{@code ForkJoinPool}/{@code Executors}
 * (common pool / pools) and {@code Thread} (ofVirtual /
 * startVirtualThread). Loaded from a jar through the allowlist
 * classloader, every door must be denied; the outcome is reported
 * as debug properties so the self-test can assert it from the
 * recording (the jar-loaded copy's statics are not visible).
 */
public class PoolOffloadRobot extends AdvancedRobot {

    private static final String[] DOORS = {
        "java.util.concurrent.SubmissionPublisher",
        "java.util.stream.Gatherers",
        "java.util.stream.Gatherer",
        "java.util.concurrent.StructuredTaskScope",
        "java.util.concurrent.CompletableFuture",
        "java.util.concurrent.ForkJoinPool",
        "java.util.concurrent.Executors",
        "java.lang.Thread",
    };

    @Override
    public void run() {
        StringBuilder denied = new StringBuilder();
        StringBuilder loaded = new StringBuilder();
        // Direct-reference attempt first: loading the helper class
        // must fail before any publisher can be constructed.
        try {
            PoolOffloadAttempt.attempt();
            loaded.append("direct;");
        } catch (LinkageError e) {
            denied.append("direct;");
        }
        for (String door : DOORS) {
            String simple = door.substring(door.lastIndexOf('.') + 1);
            try {
                Class.forName(door);
                loaded.append(simple).append(';');
            } catch (ClassNotFoundException | LinkageError e) {
                denied.append(simple).append(';');
            }
        }
        setDebugProperty("poolOffloadDenied", denied.toString());
        setDebugProperty("poolOffloadLoaded",
                loaded.length() == 0 ? "none" : loaded.toString());
        while (true) {
            execute();
        }
    }
}
