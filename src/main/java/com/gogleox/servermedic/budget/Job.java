package com.gogleox.servermedic.budget;

/** Work that is too big for one tick and is done in small steps on the server thread. */
public interface Job {
    /**
     * Does one small piece of work. A step can't be interrupted, so it should take well under the
     * tick budget.
     *
     * @return true when the whole job is finished
     */
    boolean step();

    /**
     * Called instead of {@link #step} while it waits in a tick that has no time for it. Must be cheap.
     *
     * @return true if it has waited too long and ended itself
     */
    default boolean passedOver() {
        return false;
    }

    /** Asked after each step. True leaves the rest of the work for the next tick, even if there is time. */
    default boolean restsUntilNextTick() {
        return false;
    }

    /** Called once if the job is cancelled, fails, or is still waiting when the server stops. */
    default void abandoned() {
    }
}
