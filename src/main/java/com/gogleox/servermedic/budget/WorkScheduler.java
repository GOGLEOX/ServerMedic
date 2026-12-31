package com.gogleox.servermedic.budget;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Runs all optional work inside one time budget per tick. One job runs at a time and the rest wait in
 * order, so no two jobs can each claim a full budget. It backs off as the server gets busier.
 */
public final class WorkScheduler {
    /** Stops a job made of near-instant steps from spinning on the clock. */
    private static final int MAX_STEPS_PER_TICK = 10_000;
    private static final double THROTTLED_SHARE = 0.25;
    /** Load has to drop this far below a limit before the limit is lifted, to avoid flickering. */
    private static final double RECOVERED_SHARE = 0.9;
    /** The longest rest after a step that took too long. */
    private static final int MAX_REST_TICKS = 100;
    private static final long FAILURE_MEMORY_NANOS = 300_000_000_000L;

    public enum Mode {
        NORMAL("full budget"),
        THROTTLED("ticks are slow, using a quarter of the budget"),
        DEGRADED("something in Server Medic failed recently, using a quarter of the budget"),
        PAUSED("ticks are very slow, optional work waits");

        private final String reason;

        Mode(String reason) {
            this.reason = reason;
        }

        public String reason() {
            return reason;
        }
    }

    private final long budgetNanos;
    private final int maxWaiting;
    private final double slowNanos;
    private final double verySlowNanos;
    private final LongSupplier clock;
    private final Consumer<RuntimeException> onFailure;

    private final Deque<Job> waiting = new ArrayDeque<>();
    private Job active;
    private boolean closed;
    private Mode mode = Mode.NORMAL;
    private Mode loadMode = Mode.NORMAL;
    private boolean failed;
    private long failedAt;
    private long overruns;
    private int restTicks;

    /**
     * @param slowNanos     tick time at which the budget is cut
     * @param verySlowNanos tick time at which optional work stops
     */
    public WorkScheduler(long budgetNanos, int maxWaiting, double slowNanos, double verySlowNanos,
                         LongSupplier clock, Consumer<RuntimeException> onFailure) {
        this.budgetNanos = budgetNanos;
        this.maxWaiting = maxWaiting;
        this.slowNanos = slowNanos;
        this.verySlowNanos = verySlowNanos;
        this.clock = clock;
        this.onFailure = onFailure;
    }

    /** @return false if the queue is full or the server is stopping */
    public boolean submit(Job job) {
        if (closed || waiting.size() >= maxWaiting) {
            return false;
        }
        waiting.add(job);
        return true;
    }

    /** @return false if the job already ended or was never submitted */
    public boolean cancel(Job job) {
        boolean found = remove(job);
        if (found) {
            abandon(job);
        }
        return found;
    }

    /** Sets the mode for this tick from how busy the server is. */
    public void update(double loadNanos) {
        double relief = loadMode == Mode.NORMAL ? 1 : RECOVERED_SHARE;
        if (loadNanos >= verySlowNanos * (loadMode == Mode.PAUSED ? RECOVERED_SHARE : 1)) {
            loadMode = Mode.PAUSED;
        } else if (loadNanos >= slowNanos * relief) {
            loadMode = Mode.THROTTLED;
        } else {
            loadMode = Mode.NORMAL;
        }
        if (failed && clock.getAsLong() - failedAt > FAILURE_MEMORY_NANOS) {
            failed = false;
        }
        mode = failed && loadMode != Mode.PAUSED ? Mode.DEGRADED : loadMode;
    }

    /**
     * Works on jobs until this tick's budget is gone.
     *
     * @param alreadySpent time Server Medic used this tick, which comes out of the same budget
     */
    public void run(long alreadySpent) {
        if (!busy() && waiting.isEmpty()) {
            restTicks = Math.max(0, restTicks - 1);
            return;
        }
        long share = (long) (budgetNanos * (mode == Mode.NORMAL ? 1 : THROTTLED_SHARE));
        long allowed = share - alreadySpent;
        if (mode == Mode.PAUSED || restTicks > 0 || allowed <= 0) {
            restTicks = Math.max(0, restTicks - 1);
            passOver();
            return;
        }
        long start = clock.getAsLong();
        long used = 0;
        for (int steps = 0; used < allowed && steps < MAX_STEPS_PER_TICK; steps++) {
            if (active == null) {
                if (waiting.isEmpty()) {
                    break;
                }
                active = waiting.poll();
            }
            stepActive();
            used = clock.getAsLong() - start;
            if (active != null && active.restsUntilNextTick()) {
                break;
            }
        }
        if (used > allowed * 2) {
            overruns++;
            // Pays the time back, so that the average stays inside the budget.
            restTicks = (int) Math.min(MAX_REST_TICKS, used / share);
        }
    }

    private void passOver() {
        Job job = active == null ? waiting.peek() : active;
        try {
            if (job.passedOver()) {
                remove(job);
            }
        } catch (RuntimeException e) {
            remove(job);
            reportFailure(e);
            abandon(job);
        }
    }

    private boolean remove(Job job) {
        if (job == active) {
            active = null;
            return true;
        }
        return waiting.remove(job);
    }

    private void stepActive() {
        Job job = active;
        try {
            if (job.step() && active == job) {
                active = null;
            }
        } catch (RuntimeException e) {
            active = null;
            reportFailure(e);
            abandon(job);
        }
    }

    /** Marks Server Medic as degraded for a few minutes. */
    public void reportFailure(RuntimeException e) {
        failed = true;
        failedAt = clock.getAsLong();
        onFailure.accept(e);
    }

    /** Refuses new work and abandons what is left. */
    public void close() {
        closed = true;
        if (active != null) {
            Job job = active;
            active = null;
            abandon(job);
        }
        while (!waiting.isEmpty()) {
            abandon(waiting.poll());
        }
    }

    private void abandon(Job job) {
        try {
            job.abandoned();
        } catch (RuntimeException e) {
            reportFailure(e);
        }
    }

    public Mode mode() {
        return mode;
    }

    public long budgetNanos() {
        return budgetNanos;
    }

    public boolean busy() {
        return active != null;
    }

    public int waiting() {
        return waiting.size();
    }

    public int maxWaiting() {
        return maxWaiting;
    }

    /** Ticks where a single step ran so long that optional work took over twice its budget. It then rests. */
    public long overruns() {
        return overruns;
    }
}
