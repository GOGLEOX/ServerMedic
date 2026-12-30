package com.gogleox.servermedic.diagnostic;

import com.gogleox.servermedic.budget.WorkScheduler;
import com.gogleox.servermedic.config.MedicConfig;
import com.gogleox.servermedic.log.EventLog;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** Starts scans, one at a time, and keeps the last few results until the server stops. */
public final class Scans {
    private static final int KEPT = 5;

    private final LoadedChunks loaded;
    private final WorldReader reader;
    private final LongSupplier clock;
    private final Deque<Scan> recent = new ArrayDeque<>();
    private int nextId = 1;

    public Scans(LoadedChunks loaded, WorldReader reader, LongSupplier clock) {
        this.loaded = loaded;
        this.reader = reader;
        this.clock = clock;
    }

    /**
     * @param onEnd told once when the scan ends for any reason
     * @return empty if one is running already or no work is accepted
     */
    public Optional<Scan> start(Scan.Scope scope, MedicConfig config, WorkScheduler scheduler,
                                Consumer<Scan> onEnd) {
        if (running().isPresent()) {
            return Optional.empty();
        }
        MedicConfig.Diagnostics limits = config.diagnostics();
        Scan scan = new Scan(nextId, scope, loaded, reader,
                new Scan.Limits(Duration.ofSeconds(limits.maximumDurationSeconds()), limits.maximumCandidates(),
                        limits.topResults()),
                Instant.now(), clock, ended -> {
                    EventLog.info("scan_ended", "id", ended.id(), "state", ended.state(),
                            "chunks", ended.read() + "/" + ended.total(), "ms", ended.taken().toMillis());
                    onEnd.accept(ended);
                });
        if (!scheduler.submit(scan)) {
            return Optional.empty();
        }
        nextId++;
        recent.addFirst(scan);
        if (recent.size() > KEPT) {
            recent.removeLast();
        }
        return Optional.of(scan);
    }

    public boolean cancel(Scan scan, WorkScheduler scheduler) {
        if (scan.state().ended()) {
            return false;
        }
        scan.cancelledBy("it was cancelled");
        return scheduler.cancel(scan);
    }

    public boolean isLoaded(String dimension, int x, int z) {
        return loaded.contains(dimension, x, z);
    }

    public Optional<Scan> running() {
        return recent.stream().filter(scan -> !scan.state().ended()).findFirst();
    }

    public Optional<Scan> find(int id) {
        return recent.stream().filter(scan -> scan.id() == id).findFirst();
    }

    public Optional<Scan> latest() {
        return Optional.ofNullable(recent.peekFirst());
    }

    /** The newest ended scan of a dimension or more that read anything. */
    public Optional<Scan> latestResult() {
        return recent.stream()
                .filter(scan -> scan.state().ended() && !scan.scope().chunk() && scan.read() > 0).findFirst();
    }

    /** The newest ended scan that looked at this dimension, or at all of them if it is null. */
    public Optional<Scan> latestCovering(String dimension) {
        return recent.stream()
                .filter(scan -> scan.state().ended() && !scan.scope().chunk() && scan.read() > 0)
                .filter(scan -> scan.scope().dimension() == null || scan.scope().dimension().equals(dimension))
                .findFirst();
    }
}
