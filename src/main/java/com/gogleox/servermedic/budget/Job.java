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
     * True for work a person asked for and is waiting on. It goes on slowly when the server is very busy,
     * where all other work stops.
     */
    default boolean continuesUnderLoad() {
        return false;
    }

    /** Called once if the job is cancelled, fails, or is still waiting when the server stops. */
    default void abandoned() {
    }
}
