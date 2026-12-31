package com.gogleox.servermedic.remediation;

import com.gogleox.servermedic.budget.Job;
import com.gogleox.servermedic.config.MedicConfig;
import com.gogleox.servermedic.remediation.Plan.Candidate;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** A confirmed plan. It does nothing until its start is written to disk and it is handed to the scheduler. */
public final class Execution implements Job {
    static final String TOO_BUSY = "the server was too busy";

    public enum State {
        RUNNING,
        /** Every candidate was dealt with. */
        COMPLETED,
        CANCELLED,
        /** Stopped early for a reason other than a person. */
        STOPPED,
        FAILED
    }

    private final Plan plan;
    private final Operator operator;
    private final MedicConfig.Protection protection;
    private final int perTick;
    private final Realm realm;
    private final Supplier<String> gate;
    private final LongSupplier ticks;
    private final LongSupplier clock;
    private final long deadline;
    private final Consumer<Execution> onEnd;

    private final Map<String, Integer> skipped = new LinkedHashMap<>();
    private State state = State.RUNNING;
    private String reason;
    private Instant started;
    private RuntimeException error;
    private long tick = Long.MIN_VALUE;
    private int thisTick;
    private int next;
    private int removed;
    private int failed;

    /**
     * @param gate  says why the work may not go on, or null if it may. Asked at least once in every tick
     * @param ticks a number that changes with every tick
     * @param nanos how long it may take
     * @param onEnd told once, however it ends
     */
    Execution(Plan plan, Operator operator, MedicConfig.Protection protection, int perTick, Realm realm,
              Supplier<String> gate, LongSupplier ticks, LongSupplier clock, long nanos, Consumer<Execution> onEnd) {
        this.plan = plan;
        this.operator = operator;
        this.protection = protection;
        this.perTick = perTick;
        this.realm = realm;
        this.gate = gate;
        this.ticks = ticks;
        this.clock = clock;
        this.deadline = clock.getAsLong() + nanos;
        this.onEnd = onEnd;
    }

    @Override
    public boolean step() {
        if (state != State.RUNNING) {
            return true;
        }
        if (clock.getAsLong() - deadline >= 0) {
            return end(State.STOPPED, "it took too long");
        }
        if (ticks.getAsLong() != tick) {
            tick = ticks.getAsLong();
            thisTick = 0;
            String problem = gate.get();
            if (problem != null) {
                return end(State.STOPPED, problem);
            }
        }
        if (started == null) {
            started = Instant.now();
        }
        try {
            return plan.act() == Plan.Act.CLEAR ? clearNext() : single();
        } catch (RuntimeException e) {
            // Whatever threw may have been a mod reacting to the removal, so nothing more is touched.
            error = e;
            failed++;
            return end(State.FAILED, "an error in the game or a mod, see the server log");
        }
    }

    private boolean clearNext() {
        if (next == plan.candidates().size()) {
            return end(State.COMPLETED, null);
        }
        Candidate candidate = plan.candidates().get(next++);
        thisTick++;
        String dimension = plan.area().dimension();
        Facts facts = realm.look(dimension, candidate.id(), protection.protectedTags());
        String skip = facts == null ? "gone or unloaded" : reasonToSkip(candidate, facts, dimension);
        if (skip != null) {
            skipped.merge(skip, 1, Integer::sum);
        } else if (realm.remove(dimension, candidate.id())) {
            removed++;
        } else {
            failed++;
        }
        return false;
    }

    private String reasonToSkip(Candidate candidate, Facts facts, String dimension) {
        if (!facts.type().equals(candidate.type()) || !facts.mark().equals(candidate.mark())) {
            return "changed since the preview";
        }
        if (!plan.area().contains(facts.x(), facts.y(), facts.z())) {
            return "moved out of the area";
        }
        if (!plan.filter().matches(facts)) {
            return "changed since the preview";
        }
        Protection keep = Rules.reasonToKeep(facts, plan.category(), plan.filter(), dimension, protection);
        return keep == null ? null : keep.text();
    }

    private boolean single() {
        next = 1;
        if (plan.act() == Plan.Act.SAVE) {
            String problem = realm.saveProblem();
            if (problem != null) {
                return end(State.STOPPED, problem);
            }
            return realm.save() ? done() : fail("the game reported that saving failed");
        }
        int x = plan.area().minChunkX();
        int z = plan.area().minChunkZ();
        if (!realm.isForced(plan.area().dimension(), x, z)) {
            return end(State.STOPPED, "the chunk is no longer registered");
        }
        return realm.release(plan.area().dimension(), x, z) ? done() : fail("the game didn't release it");
    }

    private boolean done() {
        removed = 1;
        return end(State.COMPLETED, null);
    }

    private boolean fail(String why) {
        failed = 1;
        return end(State.FAILED, why);
    }

    @Override
    public boolean restsUntilNextTick() {
        return thisTick >= perTick;
    }

    @Override
    public boolean passedOver() {
        return state != State.RUNNING || clock.getAsLong() - deadline >= 0 && end(State.STOPPED, TOO_BUSY);
    }

    @Override
    public void abandoned() {
        end(State.STOPPED, "Server Medic stopped its work");
    }

    /** Ends it before the next entity. What was removed stays removed. */
    void cancel(String why) {
        end(State.CANCELLED, why);
    }

    boolean end(State how, String why) {
        if (state == State.RUNNING) {
            state = how;
            reason = why;
            onEnd.accept(this);
        }
        return true;
    }

    public Plan plan() {
        return plan;
    }

    Operator operator() {
        return operator;
    }

    public State state() {
        return state;
    }

    /** Why it didn't finish, or null if it did. */
    public String reason() {
        return reason;
    }

    /** Null if it never got to do anything. */
    Instant started() {
        return started;
    }

    RuntimeException error() {
        return error;
    }

    /** How many candidates were dealt with, one way or another. */
    public int processed() {
        return next;
    }

    /** Entities removed, or 1 if a save or release worked. */
    public int removed() {
        return removed;
    }

    public int failed() {
        return failed;
    }

    public Map<String, Integer> skipped() {
        return Collections.unmodifiableMap(skipped);
    }
}
