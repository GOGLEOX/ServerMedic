package com.gogleox.servermedic.command;

import com.gogleox.servermedic.budget.WorkScheduler;
import com.gogleox.servermedic.config.MedicConfig;
import com.gogleox.servermedic.incident.Severity;
import com.gogleox.servermedic.log.FailureLog;
import com.gogleox.servermedic.monitor.JvmReading;
import com.gogleox.servermedic.monitor.Monitor;
import com.gogleox.servermedic.monitor.WindowStats;
import com.gogleox.servermedic.monitor.WorldReading;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;

/** Turns measurements into labelled lines. Missing values say so and are never shown as zero. */
final class Report {
    static final String UNAVAILABLE = "N/A";
    private static final String WARMING_UP = "warming up";
    private static final Duration MINUTE = Duration.ofMinutes(1);

    /** @param hint shown when hovering over the line, or null */
    record Line(String label, String value, Severity severity, String hint) {
        static Line of(String label, String value) {
            return new Line(label, value, Severity.NONE, null);
        }

        static Line of(String label, String value, String hint) {
            return new Line(label, value, Severity.NONE, hint);
        }
    }

    private Report() {
    }

    /** Chat shows ten lines and wraps at about 55 characters, so these are kept few and short. */
    static List<Line> health(Monitor monitor, long now, MedicConfig config, int processors) {
        Optional<WindowStats> minute = monitor.window(now, MINUTE);
        List<Line> lines = new ArrayList<>();
        lines.add(status(minute, config.alerts()));
        lines.add(new Line("TPS", tps(monitor, now),
                minute.map(m -> Severity.ofTps(m.tps(), config.alerts())).orElse(Severity.NONE),
                "Ticks per second of real time. 20 is full speed."));
        lines.add(new Line("Tick (1m)", minute.map(Report::tickTime).orElse(WARMING_UP),
                minute.map(m -> Severity.ofTickTime(m.meanNanos(), config.alerts())).orElse(Severity.NONE),
                "How long the server works on each tick. Above 50 ms it can't keep 20 TPS."));
        lines.add(Line.of("Heap", monitor.jvm().map(jvm -> heap(jvm, minute)).orElse(notYet(monitor)),
                heapHint(monitor)));
        lines.add(Line.of("CPU (1m)", minute.map(m -> cpu(m, processors)).orElse(WARMING_UP),
                "The server process's share of all cores."));
        lines.add(Line.of("GC (1m)", minute.map(Report::gc).orElse(WARMING_UP),
                "How often Java cleaned up memory, and how long that took in total."));
        lines.add(Line.of("Loaded", !config.monitoring().dimensionStatistics()
                        ? "turned off in the config"
                        : monitor.world()
                                .map(world -> loaded(world, monitor.worldAge(now)))
                                .orElse(notYet(monitor)),
                "Totals for all dimensions. See /medic dimensions."));
        return lines;
    }

    private static Line status(Optional<WindowStats> minute, MedicConfig.Alerts limits) {
        if (minute.isEmpty()) {
            return Line.of("Status", WARMING_UP);
        }
        Severity tps = Severity.ofTps(minute.get().tps(), limits);
        Severity tickTime = Severity.ofTickTime(minute.get().meanNanos(), limits);
        Severity worst = tps.or(tickTime);
        String value = switch (worst) {
            case CRITICAL -> "critical";
            case WARNING -> "warning";
            default -> "good";
        };
        List<String> reasons = new ArrayList<>();
        if (tps == Severity.WARNING || tps == Severity.CRITICAL) {
            reasons.add("TPS below " + number(tps == Severity.CRITICAL
                    ? limits.criticalTps() : limits.warningTps(), 1));
        }
        if (tickTime == Severity.WARNING || tickTime == Severity.CRITICAL) {
            reasons.add("tick time above " + number(tickTime == Severity.CRITICAL
                    ? limits.criticalMspt() : limits.warningMspt(), 1) + " ms");
        }
        return new Line("Status", reasons.isEmpty() ? value : value + ", " + String.join(" and ", reasons), worst,
                "Based on the last minute and the limits in the config.");
    }

    /** One short line for the space above the hotbar. */
    static Line live(Monitor monitor, long now, MedicConfig config) {
        Duration length = Duration.ofSeconds(Math.max(10, 2L * config.monitoring().sampleIntervalSeconds()));
        WindowStats stats = monitor.window(now, length).orElse(null);
        if (stats == null) {
            return Line.of("Live", "Server Medic: " + WARMING_UP);
        }
        String heap = monitor.jvm()
                .filter(jvm -> jvm.heapMax().isPresent())
                .map(jvm -> " | Heap " + percent((double) jvm.heapUsed() / jvm.heapMax().getAsLong()))
                .orElse("");
        return new Line("Live", "TPS " + number(stats.tps(), 1) + " | Tick " + millis(stats.meanNanos(), 1)
                + " | Peak " + millis(stats.peakNanos(), 1) + heap,
                Severity.ofTps(stats.tps(), config.alerts())
                        .or(Severity.ofTickTime(stats.meanNanos(), config.alerts())), null);
    }

    /** Figures for the whole window, then the same window in up to six parts, oldest first. */
    static List<Line> history(Monitor monitor, long now, int minutes, MedicConfig config) {
        Duration length = Duration.ofMinutes(minutes);
        WindowStats all = monitor.window(now, length).orElse(null);
        if (all == null) {
            return List.of(Line.of("History", WARMING_UP));
        }
        MedicConfig.Alerts limits = config.alerts();
        List<Line> lines = new ArrayList<>();
        Duration covered = Duration.ofNanos(all.coveredNanos());
        if (minutes > config.monitoring().historyMinutes()) {
            lines.add(Line.of("Covers", duration(covered) + ", the config keeps "
                    + config.monitoring().historyMinutes() + "m"));
        } else if (partial(covered, length)) {
            lines.add(Line.of("Covers", "only " + duration(covered) + " so far"));
        }
        lines.add(new Line("TPS", number(all.tps(), 1) + " avg", Severity.ofTps(all.tps(), limits), null));
        lines.add(new Line("Tick time", tickTime(all), Severity.ofTickTime(all.meanNanos(), limits), null));
        lines.add(Line.of("Heap", megabytes(all.peakHeap()) + " MB peak"));
        lines.add(Line.of("CPU", all.cpu().isEmpty() ? UNAVAILABLE : percent(all.cpu().getAsDouble()) + " avg"));

        int parts = (int) Math.max(1, Math.min(6, length.dividedBy(monitor.sampleInterval())));
        Duration step = length.dividedBy(parts);
        for (int part = parts; part >= 1; part--) {
            Duration newest = step.multipliedBy(part - 1);
            String label = part == 1
                    ? "Last " + duration(step)
                    : duration(step.multipliedBy(part)) + " to " + duration(newest) + " ago";
            lines.add(monitor.between(now, newest, step.multipliedBy(part))
                    .map(stats -> new Line(label, number(stats.tps(), 1) + " TPS, " + millis(stats.meanNanos(), 1)
                            + " avg, " + millis(stats.peakNanos(), 1) + " peak",
                            Severity.ofTps(stats.tps(), limits).or(Severity.ofTickTime(stats.meanNanos(), limits)),
                            null))
                    .orElse(Line.of(label, "no data")));
        }
        return lines;
    }

    /** Every dimension, the ones with the most entities first and unknown counts last. */
    static List<Line> dimensions(WorldReading world) {
        return world.dimensions().stream()
                .sorted(Comparator.comparingInt((WorldReading.Dimension d) -> d.entities().orElse(-1)).reversed()
                        .thenComparing(WorldReading.Dimension::id))
                .map(d -> Line.of(d.id(),
                        d.chunks() + " chunks, " + (d.entities().isPresent() ? d.entities().getAsInt() : UNAVAILABLE)
                                + " entities" + (d.forcedChunks() > 0 ? ", " + d.forcedChunks() + " force-loaded" : ""),
                        "Force-loaded means kept loaded with /forceload. Chunks held by other mods aren't included."))
                .toList();
    }

    static List<Line> overhead(Monitor monitor, WorkScheduler scheduler, FailureLog failures,
                               long now, MedicConfig.Resources limits, Optional<String> storageProblem) {
        Optional<WindowStats> minute = monitor.window(now, MINUTE);
        double target = limits.routineTargetMsptOverhead();
        List<Line> lines = new ArrayList<>();
        lines.add(new Line("Own time per tick (1m)", minute
                .map(m -> millis(m.ownMeanNanos(), 3) + " avg, " + millis(m.ownPeakNanos(), 3) + " peak, target "
                        + number(target, 2) + " ms")
                .orElse(WARMING_UP),
                minute.map(m -> m.ownMeanNanos() / 1e6 <= target ? Severity.GOOD : Severity.WARNING)
                        .orElse(Severity.NONE),
                "Time Server Medic spends after each tick. It isn't part of the tick time in /medic."));
        lines.add(Line.of("History", monitor.samplesStored() + " of " + monitor.samplesKept() + " samples, "
                + number(monitor.trackedBytes() / 1048576.0, 2) + " of " + limits.trackedMemoryTargetMb()
                + " MB (estimate)"));
        lines.add(Line.of("Mode", scheduler.mode() + ", " + scheduler.mode().reason(),
                "How much optional work is allowed right now."));
        lines.add(Line.of("Optional work", (scheduler.busy() ? "1 job running" : "idle") + ", "
                + scheduler.waiting() + " of " + scheduler.maxWaiting() + " waiting, budget "
                + millis(scheduler.budgetNanos(), 1) + " per tick, " + scheduler.overruns() + " overruns"));
        lines.add(new Line("Saving", storageProblem.map(problem -> "not working, " + problem).orElse("ok"),
                storageProblem.isPresent() ? Severity.CRITICAL : Severity.NONE,
                "Whether incidents and alert settings can be written to the world folder."));
        lines.add(Line.of("Internal failures", failures.count() == 0
                ? "none"
                : failures.count() + ", last " + failures.last() + " " + ago(Duration.ofNanos(failures.lastAgeNanos()))));
        return lines;
    }

    private static boolean partial(Duration covered, Duration wanted) {
        return covered.compareTo(wanted.multipliedBy(9).dividedBy(10)) < 0;
    }

    private static String tps(Monitor monitor, long now) {
        Duration longest = Duration.ofMinutes(15);
        Optional<WindowStats> all = monitor.window(now, longest);
        if (all.isEmpty()) {
            return WARMING_UP;
        }
        List<String> parts = new ArrayList<>();
        for (int minutes : new int[] {1, 5, 15}) {
            parts.add(monitor.window(now, Duration.ofMinutes(minutes))
                    .map(stats -> number(stats.tps(), 1))
                    .orElse(UNAVAILABLE) + " (" + minutes + "m)");
        }
        Duration covered = Duration.ofNanos(all.get().coveredNanos());
        if (partial(covered, longest)) {
            parts.add("only " + duration(covered) + " so far");
        }
        return String.join(", ", parts);
    }

    private static String tickTime(WindowStats stats) {
        return millis(stats.meanNanos(), 1) + " avg, " + number(stats.p95Nanos() / 1e6, 1) + " p95, "
                + number(stats.p99Nanos() / 1e6, 1) + " p99, " + number(stats.peakNanos() / 1e6, 1) + " peak";
    }

    private static String heap(JvmReading jvm, Optional<WindowStats> minute) {
        String used = megabytes(jvm.heapUsed());
        String limit = jvm.heapMax().isPresent()
                ? " of " + megabytes(jvm.heapMax().getAsLong()) + " MB ("
                        + percent((double) jvm.heapUsed() / jvm.heapMax().getAsLong()) + ")"
                : " MB, no limit set";
        return used + limit + minute.map(m -> ", peak " + megabytes(m.peakHeap()) + " MB").orElse("");
    }

    private static String heapHint(Monitor monitor) {
        return "Memory used by Java. It fills up and empties again, so a high value alone is normal."
                + monitor.jvm().map(jvm -> " Java uses another " + megabytes(jvm.nonHeapUsed())
                        + " MB outside the heap.").orElse("");
    }

    private static String cpu(WindowStats stats, int processors) {
        return stats.cpu().isEmpty()
                ? UNAVAILABLE
                : percent(stats.cpu().getAsDouble()) + " of " + processors + (processors == 1 ? " core" : " cores");
    }

    private static String gc(WindowStats stats) {
        return count(stats.gcRuns()) + " runs, " + count(stats.gcMillis()) + " ms";
    }

    private static String loaded(WorldReading world, Duration age) {
        OptionalInt entities = world.entities();
        int dimensions = world.dimensions().size();
        return world.chunks() + " chunks, " + (entities.isPresent() ? entities.getAsInt() : UNAVAILABLE)
                + " entities in " + dimensions + (dimensions == 1 ? " dimension" : " dimensions")
                + ", " + ago(age);
    }

    /** Before the first sample a value is on its way. After that, a missing one won't be coming. */
    private static String notYet(Monitor monitor) {
        return monitor.samplesStored() == 0 ? WARMING_UP : UNAVAILABLE;
    }

    private static String count(OptionalLong value) {
        return value.isPresent() ? Long.toString(value.getAsLong()) : UNAVAILABLE;
    }

    /** The two largest units, leaving out a second one that is zero: 45s, 5m, 2h 3m. */
    static String duration(Duration d) {
        long seconds = Math.max(0, d.toSeconds());
        if (seconds < 60) {
            return seconds + "s";
        }
        if (seconds < 3600) {
            return units(seconds / 60, "m", seconds % 60, "s");
        }
        if (seconds < 86_400) {
            return units(seconds / 3600, "h", seconds % 3600 / 60, "m");
        }
        return units(seconds / 86_400, "d", seconds % 86_400 / 3600, "h");
    }

    private static String units(long large, String largeUnit, long small, String smallUnit) {
        return large + largeUnit + (small == 0 ? "" : " " + small + smallUnit);
    }

    private static String ago(Duration age) {
        return duration(age) + " ago";
    }

    private static String millis(long nanos, int decimals) {
        return number(nanos / 1e6, decimals) + " ms";
    }

    private static String megabytes(long bytes) {
        return Long.toString(Math.round(bytes / 1048576.0));
    }

    private static String percent(double share) {
        return Math.round(share * 100) + "%";
    }

    /** Always uses a point, whatever language the server's system is set to. */
    static String number(double value, int decimals) {
        return String.format(Locale.ROOT, "%." + decimals + "f", value);
    }
}
