package com.gogleox.servermedic.monitor;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Times every tick and closes a sample every few seconds. Used on the server thread only. Times are
 * {@link System#nanoTime()} values passed in by the caller.
 */
public final class Monitor {
    /**
     * A server that does nothing at all for this long between ticks was paused, not slow. The vanilla
     * watchdog stops a dedicated server that hangs for as long.
     */
    private static final long PAUSE_NANOS = Duration.ofSeconds(60).toNanos();
    /** Weight of the newest tick in the load figure, which settles within about 20 ticks. */
    private static final double LOAD_WEIGHT = 0.1;

    private final long interval;
    private final MetricHistory history;
    private final Supplier<JvmReading> jvmProbe;
    private final Supplier<WorldReading> worldProbe;
    private final Consumer<RuntimeException> onFailure;

    private boolean ticking;
    private boolean anyTick;
    private long tickStart;
    private long lastTickEnd;
    private long sampleStart;
    private double loadNanos;

    /** The last reading that worked, kept to work out what the garbage collector did since. */
    private JvmReading previous;
    private JvmReading jvm;
    private WorldReading world;
    private long worldReadAt;

    /**
     * @param worldProbe null to leave dimension statistics off
     * @param onFailure  told when a reading throws. The value then counts as unavailable
     */
    public Monitor(Duration sampleInterval, Duration kept, Supplier<JvmReading> jvmProbe,
                   Supplier<WorldReading> worldProbe, Consumer<RuntimeException> onFailure) {
        this.interval = sampleInterval.toNanos();
        this.history = new MetricHistory(samples(sampleInterval, kept));
        this.jvmProbe = jvmProbe;
        this.worldProbe = worldProbe;
        this.onFailure = onFailure;
        this.previous = read(jvmProbe);
    }

    private static int samples(Duration interval, Duration kept) {
        return Math.toIntExact((kept.toSeconds() + interval.toSeconds() - 1) / interval.toSeconds());
    }

    /** Memory the history will hold on to, so a config that asks for too much can be refused. */
    public static long estimateBytes(Duration interval, Duration kept) {
        return MetricHistory.estimateBytes(samples(interval, kept));
    }

    public void tickStarted(long now) {
        if (!anyTick || now - lastTickEnd > PAUSE_NANOS || now < lastTickEnd) {
            history.clearOpen();
            sampleStart = now;
        }
        anyTick = true;
        ticking = true;
        tickStart = now;
        lastTickEnd = now;
    }

    /**
     * Records the tick, and closes the sample if it is due.
     *
     * @param readWorld false while the server is too busy for anything optional
     * @return the sample that just closed, or empty if it is still open
     */
    public Optional<WindowStats> tickEnded(long now, boolean readWorld) {
        if (!ticking || now < tickStart) {
            ticking = false;
            return Optional.empty();
        }
        ticking = false;
        lastTickEnd = now;
        long duration = now - tickStart;
        loadNanos = history.stored() == 0 && history.openTicks() == 0
                ? duration
                : loadNanos + LOAD_WEIGHT * (duration - loadNanos);
        history.recordTick(duration);
        if (now - sampleStart < interval) {
            return Optional.empty();
        }
        closeSample(now, readWorld);
        // Only the newest sample can have ended less than a nanosecond ago.
        return history.window(now, 0, 1);
    }

    private void closeSample(long now, boolean readWorld) {
        jvm = read(jvmProbe);
        WorldReading reading = readWorld && worldProbe != null ? read(worldProbe) : null;
        if (reading != null) {
            world = reading;
            worldReadAt = now;
        }
        history.commit(now, now - sampleStart, jvm,
                since(previous == null ? null : previous.gcRuns(), jvm == null ? null : jvm.gcRuns()),
                since(previous == null ? null : previous.gcMillis(), jvm == null ? null : jvm.gcMillis()),
                reading);
        if (jvm != null) {
            previous = jvm;
        }
        sampleStart = now;
    }

    private <T> T read(Supplier<T> probe) {
        try {
            return probe.get();
        } catch (RuntimeException e) {
            onFailure.accept(e);
            return null;
        }
    }

    private static OptionalLong since(OptionalLong before, OptionalLong after) {
        if (before == null || after == null || before.isEmpty() || after.isEmpty()) {
            return OptionalLong.empty();
        }
        return OptionalLong.of(Math.max(0, after.getAsLong() - before.getAsLong()));
    }

    /** Adds time Server Medic itself used, to the sample that is open now. */
    public void recordOwnTime(long nanos) {
        history.recordOwnTime(nanos);
    }

    /** Recent tick time, smoothed so that one slow tick doesn't dominate. */
    public double loadNanos() {
        return loadNanos;
    }

    /** Empty until the first sample is complete, or if nothing was sampled in that time. */
    public Optional<WindowStats> window(long now, Duration length) {
        return between(now, Duration.ZERO, length);
    }

    /** Like {@link #window}, for a stretch that ended a while ago. */
    public Optional<WindowStats> between(long now, Duration newest, Duration oldest) {
        return history.window(now, newest.toNanos(), oldest.toNanos());
    }

    /** The newest samples, oldest first. */
    public List<Reading> readings(int most) {
        return history.readings(most);
    }

    public Duration sampleInterval() {
        return Duration.ofNanos(interval);
    }

    /** The newest reading, or empty if there is none yet or the last attempt failed. */
    public Optional<JvmReading> jvm() {
        return Optional.ofNullable(jvm);
    }

    /** The newest reading that worked. Check {@link #worldAge} before trusting it as current. */
    public Optional<WorldReading> world() {
        return Optional.ofNullable(world);
    }

    public Duration worldAge(long now) {
        return Duration.ofNanos(now - worldReadAt);
    }

    public int samplesStored() {
        return history.stored();
    }

    public int samplesKept() {
        return history.capacity();
    }

    public long trackedBytes() {
        return MetricHistory.estimateBytes(history.capacity());
    }
}
