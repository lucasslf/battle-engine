package lucasslf.battle_engine.test;

import java.util.concurrent.SubmissionPublisher;

/**
 * The direct-reference half of {@link PoolOffloadRobot}: a plain
 * compile-time reference to {@code SubmissionPublisher}, whose
 * default executor is the ForkJoin common pool — work offered
 * here runs outside the robot's thread group and, on JDK 25, is
 * never charged to its CPU budget (GHSA-97x2-pr5f-f9hp, F6).
 * Kept in its own class so the robot can catch the
 * {@link LinkageError} when the allowlist loader refuses to
 * resolve the publisher; if this ever runs, the offload happened.
 */
final class PoolOffloadAttempt {

    private PoolOffloadAttempt() {
    }

    static void attempt() {
        try (SubmissionPublisher<Integer> publisher =
                new SubmissionPublisher<>()) {
            publisher.offer(1, null);
        }
    }
}
