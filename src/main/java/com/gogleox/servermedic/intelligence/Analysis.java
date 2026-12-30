package com.gogleox.servermedic.intelligence;

import com.gogleox.servermedic.diagnostic.Spot;
import com.gogleox.servermedic.diagnostic.Tally;
import com.gogleox.servermedic.incident.Incident;
import com.gogleox.servermedic.incident.Severity;
import com.gogleox.servermedic.intelligence.Finding.Kind;
import com.gogleox.servermedic.monitor.Reading;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;

/**
 * Compares the last minute with what is usual for this server and points out what stands out. It works
 * with fixed rules on numbers that were really measured, and never claims to know a cause.
 */
public final class Analysis {
    private static final Duration WINDOW = Duration.ofMinutes(1);
    private static final Duration OLDEST_COUNT = Duration.ofMinutes(5);
    private static final Duration FRESH_SCAN = Duration.ofMinutes(10);
    private static final Duration OLDEST_SCAN = Duration.ofHours(1);
    private static final Duration PATTERN_TIME = Duration.ofDays(1);
    private static final int PATTERN_INCIDENTS = 3;
    /** How far the time between incidents may be from the usual one to still count as regular. */
    private static final double REGULAR = 0.2;

    private static final int CROWDED = 150;
    private static final int MANY_ITEMS = 2000;
    private static final int MANY_ORBS = 1000;
    private static final int MANY_PROJECTILES = 500;
    private static final Set<String> PROJECTILES =
            Set.of("minecraft:arrow", "minecraft:spectral_arrow", "minecraft:trident");
    /** Findings that could have to do with slow ticks. */
    private static final Set<Kind> CONTRIBUTORS = Set.of(Kind.MORE_ENTITIES, Kind.MORE_CHUNKS, Kind.MORE_PLAYERS,
            Kind.CROWDED_CHUNK, Kind.MACHINES, Kind.ITEMS, Kind.EXPERIENCE, Kind.PROJECTILES,
            Kind.MEMORY_CLEANUP, Kind.CPU);

    private static final String MAYBE = "It may play a part in the slow ticks. That it is higher doesn't prove it.";
    private static final String COUNT_ONLY = "A count doesn't show what takes time.";

    /**
     * @param basis    what the findings are based on, as a sentence
     * @param findings the most important first
     */
    public record Result(String basis, List<Finding> findings) {
    }

    /** A count that is tracked in every sample. */
    private record Tracked(Kind kind, String name, double minDifference, Function<Reading, OptionalDouble> value) {
    }

    private static final List<Tracked> TRACKED = List.of(
            new Tracked(Kind.MORE_ENTITIES, "entities", 100, r -> toDouble(r.entities())),
            new Tracked(Kind.MORE_CHUNKS, "loaded chunks", 200, r -> toDouble(r.chunks())),
            new Tracked(Kind.MORE_PLAYERS, "players", 3, r -> toDouble(r.players())));
    private static final double TRACKED_RATIO = 1.25;

    private final Evidence evidence;
    private final List<Reading> current;
    private final List<Reading> before;
    private final List<Finding> findings = new ArrayList<>();

    private Analysis(Evidence evidence) {
        this.evidence = evidence;
        long window = Math.max(WINDOW.toNanos(), evidence.interval().toNanos() * 3);
        this.current = evidence.readings().stream()
                .filter(reading -> evidence.now() - reading.endedAt() < window).toList();
        this.before = healthy(evidence.readings().stream()
                .filter(reading -> evidence.now() - reading.endedAt() >= window).toList());
    }

    public static Result of(Evidence evidence) {
        return new Analysis(evidence).run();
    }

    private Result run() {
        String basis;
        boolean trouble = false;
        if (current.isEmpty()) {
            basis = "There is no fresh measurement, so only older records were looked at.";
        } else if (evidence.readings().size() < Usual.MIN_SAMPLES || covered(evidence.readings()) < WINDOW.toNanos()) {
            basis = "The server hasn't been measured for long enough yet. Give it a minute or two.";
        } else {
            basis = before.size() < Usual.MIN_SAMPLES
                    ? "There aren't enough normal samples yet to know what is usual here, so only the limits in the "
                            + "config count."
                    : "The last minute, compared with " + time(covered(before)) + " of normal running before it.";
            trouble = ticks();
            memory(trouble);
            if (trouble) {
                tracked();
            } else {
                spikes();
                lastIncident();
            }
        }
        scan(trouble);
        recurring();
        if (trouble && findings.stream().noneMatch(finding -> CONTRIBUTORS.contains(finding.kind()))) {
            unexplained();
        }
        findings.sort(Comparator.comparing(Finding::severity).thenComparing(Finding::confidence).reversed()
                .thenComparing(Finding::kind));
        return new Result(basis, List.copyOf(findings));
    }

    /** @return true if the server is slow right now */
    private boolean ticks() {
        long time = covered(current);
        double tps = weighted(current, Reading::tps);
        double tick = weighted(current, Reading::tickMs);
        Severity severity = bad(tps, tick);
        Optional<Usual> usual = usual(before, reading -> OptionalDouble.of(reading.tickMs()));
        Optional<Usual> usualTps = usual(before, reading -> OptionalDouble.of(reading.tps()));
        boolean unusual = usual.isPresent() && usual.get().exceededBy(tick, 5, 1.5)
                || usualTps.isPresent() && usualTps.get().median() - tps >= 1;
        String measured = number(tps) + " TPS and " + number(tick) + " ms per tick over the last " + time(time)
                + usual.map(u -> ". Usual here: " + number(usualTps.orElseThrow().median()) + " TPS, "
                        + number(u.median()) + " ms").orElse("") + ".";
        if (severity == Severity.GOOD) {
            if (usual.isPresent() && usual.get().exceededBy(tick, 10, 2)) {
                add(Kind.SLOW_TICKS, Severity.NONE, Confidence.HIGH, "Ticks take longer than usual", measured,
                        "The server still keeps up.", "Nothing has to be done. Look again if it goes on.",
                        "More players or a busier world are normal reasons for this.");
            }
            return false;
        }
        boolean between = bad(20, tick) == Severity.GOOD;
        add(Kind.SLOW_TICKS, severity, unusual ? Confidence.HIGH : Confidence.MODERATE,
                between ? "The server is slow between ticks" : "Ticks are slow", measured,
                between ? "The ticks themselves are fast enough, so time gets lost between them. The machine may be busy "
                        + "with something else."
                        : "The server needs more time per tick than it has.",
                between ? "Check what else runs on the machine."
                        : "Look at the other findings, then use a profiler to see what takes the time.",
                "This shows that the server is slow, not why.");
        return true;
    }

    private void spikes() {
        double limit = evidence.limits().criticalMspt() * 3;
        double peak = current.stream().mapToDouble(Reading::peakMs).max().orElse(0);
        if (peak < limit) {
            return;
        }
        long with = evidence.readings().stream().filter(reading -> reading.peakMs() >= limit).count();
        add(Kind.SPIKES, Severity.NONE, Confidence.MODERATE, "Single ticks take very long",
                "The slowest tick of the last minute took " + number(peak) + " ms. " + with + " of "
                        + evidence.readings().size() + " samples had one over " + number(limit) + " ms.",
                "Players may notice a short freeze. World saves, new chunks and memory cleanup can do this.",
                "If it keeps happening, use a profiler that records only slow ticks.",
                "The average is fine, so a normal profile may not show it.");
    }

    private void memory(boolean trouble) {
        long cleaning = 0;
        boolean known = true;
        for (Reading reading : current) {
            known &= reading.gcMillis().isPresent();
            cleaning += reading.gcMillis().orElse(0);
        }
        double share = cleaning * 1e6 / covered(current);
        boolean cleaningMuch = known && share >= 0.1;
        if (cleaningMuch) {
            add(Kind.MEMORY_CLEANUP, trouble ? Severity.WARNING : Severity.NONE, Confidence.MODERATE,
                    "Java spends a lot of time cleaning up memory",
                    "Memory cleanup ran for " + percent(share) + " of the last " + time(covered(current)) + ".",
                    trouble ? "It may play a part in the slow ticks." : "Ticks are fine at the moment.",
                    "Check how much memory the server is allowed to use, and what fills it.",
                    "Some collectors work next to the server without stopping it, and that time counts here too.");
        }
        if (evidence.heapMax().isPresent() && evidence.heapMax().getAsLong() > 0
                && current.stream().allMatch(reading -> reading.heap().isPresent())) {
            double lowest = current.stream().mapToLong(reading -> reading.heap().getAsLong()).min().orElse(0)
                    / (double) evidence.heapMax().getAsLong();
            if (lowest * 100 >= evidence.limits().warningHeapPercent()) {
                boolean matters = trouble && cleaningMuch;
                add(Kind.MEMORY, matters ? Severity.WARNING : Severity.NONE, Confidence.MODERATE, "Memory stays nearly full",
                        "At least " + percent(lowest) + " of the heap was in use for the last "
                                + time(covered(current)) + ".",
                        matters ? "Java has to clean up often, which may play a part in the slow ticks."
                                : "On its own this is no sign of lag. Java often fills its memory before it cleans up.",
                        matters ? "Give the server more memory, or find out what fills it."
                                : "Nothing has to be done while ticks are normal and memory cleanup is short.",
                        "It can't tell memory that is needed from memory that could be freed.");
            }
        }
        List<Reading> withCpu = current.stream().filter(reading -> reading.cpu().isPresent()).toList();
        double cpu = withCpu.isEmpty() ? 0 : weighted(withCpu, reading -> reading.cpu().getAsDouble());
        if (cpu >= 0.9) {
            add(Kind.CPU, trouble ? Severity.WARNING : Severity.NONE, Confidence.MODERATE, "All processor cores are busy",
                    "The server process used " + percent(cpu) + " of all cores.",
                    trouble ? "Work may be waiting for a free core." : "Ticks are fine at the moment.",
                    "Use a profiler that looks at all threads.",
                    "Creating new terrain and memory cleanup also use many cores.");
        }
    }

    private void tracked() {
        boolean morePlayers = compare(TRACKED.get(2), current, before).isPresent();
        for (Tracked tracked : TRACKED) {
            List<Reading> counted = lastCounted(tracked);
            compare(tracked, counted, before).ifPresent(change -> {
                boolean old = counted != current;
                boolean comparable = tracked.kind() == Kind.MORE_PLAYERS || !morePlayers;
                add(tracked.kind(), Severity.WARNING,
                        old ? Confidence.LOW : comparable ? Confidence.HIGH : Confidence.MODERATE,
                        "More " + tracked.name() + " than usual",
                        change + (old ? ", counted " + time(evidence.now() - counted.get(0).endedAt()) + " ago." : "."),
                        MAYBE,
                        switch (tracked.kind()) {
                            case MORE_ENTITIES -> "Run /medic diagnose to see which types there are and where.";
                            case MORE_CHUNKS -> "See /medic dimensions, and /medic chunks forced for chunks kept loaded.";
                            default -> "Check if ticks get better when fewer are online.";
                        },
                        old ? "Counting stops while the server is overloaded, so this may have changed."
                                : comparable ? "It is a total for all dimensions, without types or places."
                                : "More players are online too, which raises this by itself.");
            });
        }
    }

    /** The current samples, or if counting has stopped, the last one from before that. */
    private List<Reading> lastCounted(Tracked tracked) {
        if (counted(tracked, current)) {
            return current;
        }
        List<Reading> all = evidence.readings();
        for (int i = all.size() - 1; i >= 0; i--) {
            Reading reading = all.get(i);
            if (evidence.now() - reading.endedAt() > OLDEST_COUNT.toNanos()) {
                break;
            }
            if (tracked.value().apply(reading).isPresent()) {
                return List.of(reading);
            }
        }
        return current;
    }

    private static boolean counted(Tracked tracked, List<Reading> readings) {
        return readings.stream().anyMatch(reading -> tracked.value().apply(reading).isPresent());
    }

    /** Describes how a count went up, or empty if it didn't clearly. */
    private static Optional<String> compare(Tracked tracked, List<Reading> during, List<Reading> before) {
        OptionalDouble value = during.stream().map(tracked.value()).filter(OptionalDouble::isPresent)
                .mapToDouble(OptionalDouble::getAsDouble).average();
        return value.isEmpty() ? Optional.empty() : usual(before, tracked.value())
                .filter(usual -> usual.exceededBy(value.getAsDouble(), tracked.minDifference(), TRACKED_RATIO))
                .map(usual -> Math.round(value.getAsDouble()) + " " + tracked.name() + ", usually "
                        + Math.round(usual.median()));
    }

    /** While things are fine, what was different the last time they weren't. */
    private void lastIncident() {
        Incident incident = evidence.incidents().stream()
                .filter(i -> i.kind() == Incident.Kind.LAG && !i.open()).findFirst().orElse(null);
        if (incident == null) {
            return;
        }
        List<Reading> during = evidence.readings().stream().filter(reading -> within(incident, reading)).toList();
        List<Reading> earlier = healthy(evidence.readings().stream()
                .filter(reading -> wall(reading).isBefore(incident.startedAt())).toList());
        if (during.size() < 3 || earlier.size() < Usual.MIN_SAMPLES) {
            return;
        }
        List<String> changes = TRACKED.stream().flatMap(t -> compare(t, during, earlier).stream()).toList();
        boolean countsKnown = TRACKED.stream().allMatch(tracked -> counted(tracked, during));
        if (changes.isEmpty() && !countsKnown) {
            return;
        }
        String ago = time(Duration.between(incident.lastBadAt(), evidence.wall()).toNanos());
        add(Kind.LAST_INCIDENT, Severity.NONE, Confidence.HIGH,
                changes.isEmpty() ? "The last lag had no change in counts"
                        : "Counts were higher during the last lag",
                "Incident " + incident.id() + " ended " + ago + " ago. "
                        + (changes.isEmpty() ? "Entities, loaded chunks and players were about the same as before it."
                                : "During it: " + String.join("; ", changes) + "."),
                changes.isEmpty() ? "Something else was behind it, or a type of thing changed that totals don't show."
                        : "Both happened at the same time. That doesn't prove a cause.",
                "If it comes back, run /medic diagnose while it lasts, or use a profiler.",
                "Only totals are recorded over time, not types or places.");
    }

    private void scan(boolean trouble) {
        Evidence.Seen scan = evidence.scan();
        if (scan == null || scan.age().compareTo(OLDEST_SCAN) > 0) {
            return;
        }
        boolean fresh = scan.age().compareTo(FRESH_SCAN) <= 0;
        Severity severity = trouble ? Severity.WARNING : Severity.NONE;
        Confidence confidence = fresh ? Confidence.MODERATE : Confidence.LOW;
        String when = ", in the scan " + time(scan.age().toNanos()) + " ago"
                + (scan.percentRead() < 100 ? ", which read " + scan.percentRead() + "% of the chunks" : "") + ".";
        String meaning = trouble ? "It may play a part in the slow ticks." : "Ticks are fine, so it may be harmless.";
        spot(Kind.CROWDED_CHUNK, scan.crowded(), "entities", severity, confidence, when, meaning);
        spot(Kind.MACHINES, scan.machines(), "block entities", severity, confidence, when, meaning);
        many(Kind.ITEMS, "items on the ground", Set.of("minecraft:item"), MANY_ITEMS, severity, confidence, when, meaning);
        many(Kind.EXPERIENCE, "experience orbs", Set.of("minecraft:experience_orb"), MANY_ORBS, severity, confidence,
                when, meaning);
        many(Kind.PROJECTILES, "arrows and tridents", PROJECTILES, MANY_PROJECTILES, severity, confidence, when, meaning);
    }

    private void spot(Kind kind, List<Spot> spots, String name, Severity severity, Confidence confidence, String when,
                      String meaning) {
        List<Spot> full = spots.stream().filter(spot -> spot.ticking() && spot.count() >= CROWDED).toList();
        if (full.isEmpty()) {
            return;
        }
        Spot first = full.get(0);
        String more = full.size() == 1 ? "" : " " + (full.size() - 1) + " more "
                + (full.size() == 2 ? "chunk has" : "chunks have") + " " + CROWDED + " or more.";
        add(kind, severity, confidence, "One chunk holds " + first.count() + " " + name,
                first.count() + " " + name + ", mostly " + first.mostly().replace("minecraft:", "") + " (" + first.ofThat() + ")" + when + more,
                meaning, "Go and see what it is. Farms, storage and decoration are common reasons.", COUNT_ONLY, first);
    }

    private void many(Kind kind, String name, Set<String> types, int limit, Severity severity, Confidence confidence,
                      String when, String meaning) {
        long count = evidence.scan().entities().stream().filter(type -> types.contains(type.name()))
                .mapToLong(Tally.Count::count).sum();
        if (count >= limit) {
            add(kind, severity, confidence, "There are " + count + " " + name, count + " " + name + when, meaning,
                    "Find out where they come from. The scan's crowded list may show the place.", COUNT_ONLY);
        }
    }

    private void recurring() {
        List<Incident> lag = evidence.incidents().stream()
                .filter(incident -> incident.kind() == Incident.Kind.LAG)
                .filter(incident -> incident.startedAt().isAfter(evidence.wall().minus(PATTERN_TIME)))
                .toList();
        if (lag.size() < PATTERN_INCIDENTS) {
            return;
        }
        List<Long> gaps = new ArrayList<>();
        for (int i = 1; i < lag.size(); i++) {
            gaps.add(Duration.between(lag.get(i).startedAt(), lag.get(i - 1).startedAt()).toNanos());
        }
        long typical = gaps.stream().sorted().toList().get(gaps.size() / 2);
        boolean regular = gaps.size() >= PATTERN_INCIDENTS
                && gaps.stream().allMatch(gap -> Math.abs(gap - typical) <= typical * REGULAR);
        Instant newest = lag.get(0).startedAt();
        add(Kind.RECURRING, Severity.WARNING, regular ? Confidence.HIGH : Confidence.MODERATE,
                regular ? "Lag comes back about every " + time(typical) : "Lag keeps coming back",
                lag.size() + " lag incidents started in the last day, the newest "
                        + time(Duration.between(newest, evidence.wall()).toNanos()) + " ago.",
                regular ? "Something that runs on a timer may be behind it, such as a backup, a restart script or a farm."
                        : "They don't come at regular times.",
                regular ? "Compare the times in /medic incidents with what runs on the server."
                        : "Compare the times in /medic incidents with what players were doing.",
                "Only the newest incidents are compared, and time without the server running isn't known.");
    }

    private void unexplained() {
        Evidence.Seen scan = evidence.scan();
        boolean scanned = scan != null && scan.age().compareTo(FRESH_SCAN) <= 0;
        boolean counted = before.size() >= Usual.MIN_SAMPLES
                && TRACKED.stream().allMatch(tracked -> counted(tracked, current));
        add(Kind.UNEXPLAINED, Severity.WARNING, Confidence.LOW, "Nothing measured explains it",
                "Memory and processor use show nothing unusual. "
                        + (counted ? "Entities, chunks and players are about as usual. "
                                : "Entities, chunks and players can't be compared right now. ")
                        + (scanned ? "The last scan found nothing big." : "There is no recent scan."),
                "The time may go to something Server Medic doesn't measure, such as a single machine or a mod.",
                scanned ? "Use a profiler. It shows what really takes the time."
                        : "Run /medic diagnose first. If that shows nothing, use a profiler.",
                "Not finding anything doesn't mean that nothing is there.");
    }

    private void add(Kind kind, Severity severity, Confidence confidence, String summary, String measured,
                     String meaning, String advice, String limits) {
        add(kind, severity, confidence, summary, measured, meaning, advice, limits, null);
    }

    private void add(Kind kind, Severity severity, Confidence confidence, String summary, String measured,
                     String meaning, String advice, String limits, Spot place) {
        findings.add(new Finding(kind, severity, confidence, summary, measured, meaning, advice, limits, place));
    }

    /** Leaves out everything that was already a problem, so that lag never becomes what is usual. */
    private List<Reading> healthy(List<Reading> readings) {
        return readings.stream()
                .filter(reading -> bad(reading.tps(), reading.tickMs()) == Severity.GOOD)
                .filter(reading -> evidence.incidents().stream().noneMatch(incident -> within(incident, reading)))
                .toList();
    }

    private boolean within(Incident incident, Reading reading) {
        Instant ended = wall(reading);
        return ended.isAfter(incident.startedAt()) && (incident.open() || !ended.isAfter(incident.lastBadAt()));
    }

    private Instant wall(Reading reading) {
        return evidence.wall().minusNanos(evidence.now() - reading.endedAt());
    }

    private Severity bad(double tps, double tickMs) {
        return Severity.ofTps(tps, evidence.limits()).or(Severity.ofTickTime((long) (tickMs * 1e6), evidence.limits()));
    }

    private static Optional<Usual> usual(List<Reading> readings, Function<Reading, OptionalDouble> value) {
        return Usual.of(readings.stream().map(value).filter(OptionalDouble::isPresent)
                .mapToDouble(OptionalDouble::getAsDouble).toArray());
    }

    private static long covered(List<Reading> readings) {
        return readings.stream().mapToLong(Reading::coveredNanos).sum();
    }

    private static double weighted(List<Reading> readings, ToDoubleFunction<Reading> value) {
        return readings.stream().mapToDouble(r -> value.applyAsDouble(r) * r.coveredNanos()).sum() / covered(readings);
    }

    private static OptionalDouble toDouble(OptionalInt value) {
        return value.isPresent() ? OptionalDouble.of(value.getAsInt()) : OptionalDouble.empty();
    }

    private static String number(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }

    private static String percent(double share) {
        return Math.round(share * 100) + "%";
    }

    private static String time(long nanos) {
        return Duration.ofNanos(nanos).toMinutes() < 1 ? nanos / 1_000_000_000L + "s"
                : Duration.ofNanos(nanos).toHours() < 1 ? Duration.ofNanos(nanos).toMinutes() + "m"
                : Duration.ofNanos(nanos).toHours() + "h";
    }
}
