package lucasslf.battle_engine.viewer;

import lucasslf.battle_engine.BattleControl;

/**
 * {@link BattleControl} for local battles: paces turns to a target
 * turns-per-second (0 = flat out), blocks while paused, releases a
 * counted number of turns on step, and aborts on stop.
 *
 * <p>Control commands arrive on another thread (the runner's stdin
 * reader); all state is guarded by this object's monitor. Pacing
 * uses a deadline that is re-anchored whenever the speed changes or
 * the battle resumes, so a long pause does not cause a catch-up
 * burst.
 */
final class PacingControl implements BattleControl {

    private double tps; // 0 = flat out
    private boolean paused;
    private long stepCredits;
    private boolean stopped;
    private long nextDeadlineNanos;

    PacingControl(double tps, boolean startPaused) {
        this.tps = tps;
        this.paused = startPaused;
    }

    @Override
    public synchronized void onTurn(long turn) throws InterruptedException {
        if (stopped) {
            throw new InterruptedException("battle stopped");
        }
        if (paused) {
            if (stepCredits > 0) {
                stepCredits--;
                return;
            }
            while (paused && stepCredits == 0 && !stopped) {
                wait();
            }
            if (stopped) {
                throw new InterruptedException("battle stopped");
            }
            if (stepCredits > 0) {
                stepCredits--;
                nextDeadlineNanos = 0;
                return;
            }
            // Resumed: re-anchor pacing below.
            nextDeadlineNanos = 0;
        }
        if (tps <= 0) {
            return;
        }
        long period = (long) (1_000_000_000.0 / tps);
        long now = System.nanoTime();
        if (nextDeadlineNanos == 0 || nextDeadlineNanos < now - period) {
            nextDeadlineNanos = now + period;
            return;
        }
        long sleep = nextDeadlineNanos - now;
        nextDeadlineNanos += period;
        if (sleep > 0) {
            // wait() releases the monitor so pause/stop commands are
            // not blocked behind the pacing sleep; loop because a
            // notify may arrive before the deadline.
            long wakeAt = System.nanoTime() + sleep;
            while (!stopped && !paused) {
                long remainingMs = (wakeAt - System.nanoTime()) / 1_000_000;
                if (remainingMs <= 0) {
                    break;
                }
                wait(remainingMs);
            }
            if (stopped) {
                throw new InterruptedException("battle stopped");
            }
            if (paused) {
                // Pause requested mid-sleep: hold here until resumed
                // or stepped, exactly like pausing between turns.
                nextDeadlineNanos = 0;
                onTurn(turn);
            }
        }
    }

    synchronized void pause() {
        paused = true;
        notifyAll();
    }

    synchronized void resume() {
        paused = false;
        stepCredits = 0;
        nextDeadlineNanos = 0;
        notifyAll();
    }

    /** Release {@code turns} turns while staying paused. */
    synchronized void step(long turns) {
        paused = true;
        stepCredits += Math.max(1, turns);
        notifyAll();
    }

    synchronized void setTps(double newTps) {
        tps = newTps;
        nextDeadlineNanos = 0;
        notifyAll();
    }

    synchronized void stop() {
        stopped = true;
        notifyAll();
    }

    synchronized boolean isPaused() {
        return paused;
    }

    synchronized double tps() {
        return tps;
    }
}
