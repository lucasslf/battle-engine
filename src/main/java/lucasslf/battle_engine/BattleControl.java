package lucasslf.battle_engine;

/**
 * Optional pacing/control hook for a battle (local visualizer
 * plan, slice 0): pause, step, speed control, and stop for a
 * locally watched battle. Production passes no control (the
 * three-argument {@link BattleEngine} constructor) and runs
 * flat-out exactly as before.
 *
 * <p>{@link #onTurn(long)} is called on the engine thread once
 * per simulated turn, after that turn has been recorded and
 * before the robots are released to act on it. Blocking in the
 * call therefore pauses the battle with the recorded turn
 * already visible to a recording consumer; returning releases
 * the next turn. Parked robot threads stay frozen while the
 * call blocks, so pacing/pausing does not give robots extra
 * compute time and does not change the battle outcome for a
 * given seed (a robot already skipped for exceeding its CPU
 * budget may still finish its work while paused, as with any
 * CPU-budget-bound battle).
 *
 * <p>Throwing {@link InterruptedException} — or interrupting
 * the engine thread, whether it is blocked in the call or the
 * interrupt lands between turns — aborts
 * the battle: robot threads are wound down through the normal
 * round-end path, no results are returned, the recording gets
 * no {@code battle_ended} event, and
 * {@link BattleEngine#runBattle} throws {@link java.io.IOException}
 * with the {@code InterruptedException} as its cause and the
 * engine thread's interrupt status restored. A runtime
 * exception likewise aborts the battle and propagates as-is.
 *
 * <p>Implementations must not call back into the engine or
 * block waiting for robot threads: the call runs under the
 * engine's turn lock, which parked robots need in order to
 * proceed once the call returns.
 */
@FunctionalInterface
public interface BattleControl {

    /**
     * Called once per turn, after the turn is recorded.
     *
     * @param turn the recorded turn number: 0-based within the
     *             current round, matching the {@code turn} field
     *             of the recording's turn event (it resets to 0
     *             each round)
     * @throws InterruptedException to abort the battle
     */
    void onTurn(long turn) throws InterruptedException;
}
