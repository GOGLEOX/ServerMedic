package com.gogleox.servermedic.incident;

import com.google.gson.JsonObject;

import java.time.Duration;
import java.time.Instant;
import java.util.OptionalInt;
import java.util.UUID;

/**
 * One stretch of trouble, from the first bad sample to the last.
 *
 * @param id        counts up and is never reused in a world
 * @param session   the server run it happened in
 * @param severity  the worst it got
 * @param startedAt when the first bad sample began, by the system clock
 * @param lastBadAt when the last sample that wasn't healthy ended, by the system clock
 * @param observed  measured time between the two. Unlike the timestamps, clock changes don't affect it
 * @param before    the last healthy sample before it, or null if there was none
 * @param worst     the lowest TPS, slowest average tick and highest heap use of any sample
 * @param peakTick  the slowest single tick, in milliseconds
 * @param after     the sample that ended it, or null unless it recovered
 */
public record Incident(
        long id,
        UUID session,
        Kind kind,
        Severity severity,
        State state,
        Instant startedAt,
        Instant lastBadAt,
        Duration observed,
        Levels before,
        Levels worst,
        double peakTick,
        Levels after) {

    public enum Kind {
        /** Low TPS and slow ticks are the same problem seen from two sides, so they share an incident. */
        LAG("lag"),
        MEMORY("high memory");

        private final String label;

        Kind(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    public enum State {
        OPEN,
        RECOVERED,
        /** The server stopped before it was over, so how it ended is unknown. */
        INTERRUPTED
    }

    /** @param tick average tick time in milliseconds */
    public record Levels(double tps, double tick, OptionalInt heapPercent) {
        Levels worse(Levels other) {
            OptionalInt heap = heapPercent.isEmpty() || other.heapPercent.isPresent()
                    && other.heapPercent.getAsInt() > heapPercent.getAsInt() ? other.heapPercent : heapPercent;
            return new Levels(Math.min(tps, other.tps), Math.max(tick, other.tick), heap);
        }
    }

    public boolean open() {
        return state == State.OPEN;
    }

    Incident interrupted() {
        return new Incident(id, session, kind, severity, State.INTERRUPTED, startedAt, lastBadAt, observed,
                before, worst, peakTick, null);
    }

    /** The form used in the history file and in reports. */
    public JsonObject toJson() {
        JsonObject json = new JsonObject();
        json.addProperty("id", id);
        json.addProperty("session", session.toString());
        json.addProperty("kind", kind.name());
        json.addProperty("severity", severity.name());
        json.addProperty("state", state.name());
        json.addProperty("started_utc", startedAt.toString());
        json.addProperty("last_bad_utc", lastBadAt.toString());
        json.addProperty("observed_ms", observed.toMillis());
        json.addProperty("peak_tick_ms", round(peakTick));
        addLevels(json, "before", before);
        addLevels(json, "worst", worst);
        addLevels(json, "after", after);
        return json;
    }

    private static void addLevels(JsonObject json, String name, Levels levels) {
        if (levels == null) {
            return;
        }
        JsonObject part = new JsonObject();
        part.addProperty("tps", round(levels.tps()));
        part.addProperty("tick_ms", round(levels.tick()));
        if (levels.heapPercent().isPresent()) {
            part.addProperty("heap_percent", levels.heapPercent().getAsInt());
        }
        json.add(name, part);
    }

    private static double round(double value) {
        return Math.round(value * 100) / 100.0;
    }
}
