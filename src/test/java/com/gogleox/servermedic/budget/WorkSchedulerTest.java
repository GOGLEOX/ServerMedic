package com.gogleox.servermedic.budget;

import com.gogleox.servermedic.budget.WorkScheduler.Mode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkSchedulerTest {
    private static final double MS = 1e6;

    private long now;
    private final List<RuntimeException> failures = new ArrayList<>();
    private final WorkScheduler scheduler =
            new WorkScheduler(1000, 3, 50 * MS, 75 * MS, () -> now, failures::add);

    /** A job whose steps each move the clock on by a set amount. */
    private class TimedJob implements Job {
        private final long cost;
        private int left;
        private int done;
        private boolean abandoned;

        TimedJob(int steps, long cost) {
            this.left = steps;
            this.cost = cost;
        }

        @Override
        public boolean step() {
            now += cost;
            done++;
            return --left == 0;
        }

        @Override
        public void abandoned() {
            abandoned = true;
        }
    }

    @Test
    void aJobCanLeaveTheRestForTheNextTick() {
        int[] done = {0};
        scheduler.submit(new Job() {
            @Override
            public boolean step() {
                done[0]++;
                return false;
            }

            @Override
            public boolean restsUntilNextTick() {
                return done[0] % 3 == 0;
            }
        });
        scheduler.run(0);
        assertEquals(3, done[0]);
        scheduler.run(0);
        assertEquals(6, done[0]);
    }

    @Test
    void jobsShareOneBudgetAndRunInOrder() {
        TimedJob first = new TimedJob(15, 100);
        TimedJob second = new TimedJob(15, 100);
        scheduler.submit(first);
        scheduler.submit(second);

        scheduler.run(0);
        assertEquals(10, first.done);
        assertEquals(0, second.done);
        scheduler.run(0);
        assertEquals(15, first.done);
        assertEquals(5, second.done);
        scheduler.run(0);
        assertFalse(scheduler.busy());
        assertEquals(3000, now);
    }

    @Test
    void timeAlreadySpentComesOutOfTheSameBudget() {
        TimedJob job = new TimedJob(100, 100);
        scheduler.submit(job);

        scheduler.run(700);
        assertEquals(3, job.done);
        scheduler.run(1000);
        assertEquals(3, job.done);
    }

    @Test
    void aStepThatRunsLongIsCountedAndEndsTheTurn() {
        TimedJob job = new TimedJob(5, 5000);
        scheduler.submit(job);

        scheduler.run(0);
        assertEquals(1, job.done);
        assertEquals(1, scheduler.overruns());
    }

    @Test
    void restsAfterALongStepUntilTheAverageFitsTheBudget() {
        TimedJob job = new TimedJob(5, 5000);
        scheduler.submit(job);
        int ticks = 0;
        while (job.left > 0) {
            scheduler.run(0);
            ticks++;
        }
        assertTrue(now <= (ticks + 5) * 1000L, now + " in " + ticks);
        assertEquals(5, scheduler.overruns());
    }

    @Test
    void aWaitingJobCanGiveUp() {
        int[] asked = {0};
        scheduler.submit(new Job() {
            @Override
            public boolean step() {
                throw new AssertionError();
            }

            @Override
            public boolean passedOver() {
                return ++asked[0] == 3;
            }
        });
        modeAt(100);
        for (int i = 0; i < 5; i++) {
            scheduler.run(0);
        }
        assertEquals(3, asked[0]);
        assertEquals(0, scheduler.waiting());
    }

    @Test
    void stepsThatTakeNoTimeCannotLoopForever() {
        TimedJob job = new TimedJob(Integer.MAX_VALUE, 0);
        scheduler.submit(job);
        scheduler.run(0);
        assertEquals(10_000, job.done);
    }

    @Test
    void queueIsLimited() {
        for (int i = 0; i < 3; i++) {
            assertTrue(scheduler.submit(new TimedJob(1, 1)));
        }
        assertFalse(scheduler.submit(new TimedJob(1, 1)));
    }

    @Test
    void backsOffUnderLoadAndRecoversWithSomeMargin() {
        assertEquals(Mode.NORMAL, modeAt(49));
        assertEquals(Mode.THROTTLED, modeAt(50));
        assertEquals(Mode.THROTTLED, modeAt(46));
        assertEquals(Mode.NORMAL, modeAt(44));
        assertEquals(Mode.PAUSED, modeAt(75));
        assertEquals(Mode.PAUSED, modeAt(70));
        assertEquals(Mode.THROTTLED, modeAt(60));

        TimedJob job = new TimedJob(100, 100);
        scheduler.submit(job);
        scheduler.run(0);
        assertEquals(3, job.done);
        modeAt(80);
        scheduler.run(0);
        assertEquals(3, job.done);
    }

    private Mode modeAt(double ms) {
        scheduler.update(ms * MS);
        return scheduler.mode();
    }

    @Test
    void aFailingJobIsDroppedAndTheNextOneRuns() {
        boolean[] told = {false};
        scheduler.submit(new Job() {
            @Override
            public boolean step() {
                throw new IllegalStateException("broken");
            }

            @Override
            public void abandoned() {
                told[0] = true;
            }
        });
        TimedJob next = new TimedJob(1, 1);
        scheduler.submit(next);

        scheduler.run(0);
        assertEquals(1, failures.size());
        assertTrue(told[0]);
        assertEquals(1, next.done);

        assertEquals(Mode.DEGRADED, modeAt(1));
        assertEquals(Mode.PAUSED, modeAt(100));
        now += 301_000_000_000L;
        assertEquals(Mode.NORMAL, modeAt(1));
    }

    @Test
    void cancelAndCloseTellEveryUnfinishedJob() {
        TimedJob running = new TimedJob(100, 100);
        TimedJob queued = new TimedJob(1, 1);
        TimedJob last = new TimedJob(1, 1);
        scheduler.submit(running);
        scheduler.submit(queued);
        scheduler.submit(last);
        scheduler.run(0);

        assertTrue(scheduler.cancel(queued));
        assertFalse(scheduler.cancel(queued));
        assertTrue(queued.abandoned);

        scheduler.close();
        assertTrue(running.abandoned && last.abandoned);
        assertFalse(scheduler.busy());
        assertFalse(scheduler.submit(new TimedJob(1, 1)));
    }
}
