package com.gogleox.servermedic.command;

import com.gogleox.servermedic.command.Report.Line;
import com.gogleox.servermedic.diagnostic.Scan;
import com.gogleox.servermedic.diagnostic.Spot;
import com.gogleox.servermedic.diagnostic.Tally;
import com.gogleox.servermedic.diagnostic.Tally.Count;
import com.gogleox.servermedic.incident.Severity;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/** Describes scans in words. */
final class ScanText {
    /** Shown with every ranking, because a count alone doesn't show what costs time. */
    static final String CAVEAT = "A high count may play a part in lag, but doesn't prove it.";
    private static final int SHORT_LIST = 3;

    private ScanText() {
    }

    static String title(Scan scan) {
        return "Scan " + scan.id() + ", " + scope(scan);
    }

    static String scope(Scan scan) {
        Scan.Scope scope = scan.scope();
        if (scope.chunk()) {
            return "chunk " + scope.x() + " " + scope.z() + " in " + scope.dimension();
        }
        return scope.dimension() == null ? "all dimensions" : scope.dimension();
    }

    static Line state(Scan scan) {
        String taken = seconds(scan);
        return switch (scan.state()) {
            case WAITING, RUNNING -> Line.of("State", "running for " + taken);
            case COMPLETE -> new Line("State", "complete, took " + taken, Severity.GOOD, null);
            case PARTIAL -> new Line("State", "not complete, " + scan.reason(), Severity.WARNING, null);
            case CANCELLED -> new Line("State", "stopped early, " + scan.reason(), Severity.WARNING, null);
        };
    }

    static Line coverage(Scan scan) {
        int percent = scan.total() == 0 ? 100 : (int) (scan.read() * 100L / scan.total());
        return Line.of("Chunks read", scan.read() + " of " + scan.total() + " (" + percent + "%)"
                        + (scan.unloaded() == 0 ? "" : ", " + scan.unloaded() + " unloaded meanwhile"),
                "Fully loaded chunks when the scan started. /medic also counts chunks that are only partly loaded.");
    }

    static List<Line> summary(Scan scan) {
        Tally sum = scan.sum();
        List<Line> lines = new ArrayList<>();
        lines.add(state(scan));
        lines.add(coverage(scan));
        lines.add(Line.of("Entities", sum.entityTotal() + ", " + sum.tickingEntities() + " in active chunks",
                "Entities outside active chunks are loaded but stand still. Things kept moving while the scan "
                        + "ran, so this isn't a count of a single moment."));
        if (sum.entityTotal() > 0) {
            lines.add(Line.of("Most common", shortList(sum.entities()), CAVEAT));
        }
        lines.add(Line.of("Block entities", String.valueOf(sum.blockEntityTotal()),
                "Blocks with extra data, such as chests, furnaces and machines."));
        if (sum.blockEntityTotal() > 0) {
            lines.add(Line.of("Most common", shortList(sum.blockEntities()), CAVEAT));
        }
        return lines;
    }

    /** Everything about one chunk. */
    static List<Line> chunk(Scan scan, boolean forced) {
        Tally sum = scan.sum();
        List<Line> lines = new ArrayList<>();
        lines.add(Line.of("State", (sum.tickingChunks() > 0 ? "active" : "loaded, not active")
                + (forced ? ", kept loaded with /forceload" : "")));
        lines.add(Line.of("Entities", String.valueOf(sum.entityTotal())));
        if (sum.entityTotal() > 0) {
            lines.add(Line.of("Types", list(sum.entities(), Page.SIZE), CAVEAT));
        }
        lines.add(Line.of("Block entities", String.valueOf(sum.blockEntityTotal())));
        if (sum.blockEntityTotal() > 0) {
            lines.add(Line.of("Types", list(sum.blockEntities(), Page.SIZE), CAVEAT));
        }
        return lines;
    }

    static List<Line> counts(List<Count> counts) {
        long total = counts.stream().mapToLong(Count::count).sum();
        return counts.stream().map(count -> Line.of(count.name(), count.count() + " ("
                + Math.round(count.count() * 100.0 / total) + "%)", CAVEAT)).toList();
    }

    static Line spot(Spot spot) {
        return Line.of(spot.dimension() + " " + spot.x() + " " + spot.z(),
                spot.count() + ", mostly " + plain(spot.mostly()) + " (" + spot.ofThat() + ")",
                "Chunk coordinates. " + (spot.ticking() ? "This chunk is active." : "This chunk isn't active.")
                        + " " + CAVEAT);
    }

    static String seconds(Scan scan) {
        return Report.number(scan.taken().toMillis() / 1000.0, 1) + "s";
    }

    private static String shortList(List<Count> counts) {
        return list(counts, SHORT_LIST);
    }

    private static String list(List<Count> counts, int most) {
        String text = counts.stream().limit(most)
                .map(count -> plain(count.name()) + " " + count.count())
                .collect(Collectors.joining(", "));
        return counts.size() > most ? text + ", " + moreTypes(counts.size() - most) : text;
    }

    static String moreTypes(int count) {
        return count + (count == 1 ? " more type" : " more types");
    }

    /** Vanilla names are clear without the part before the colon. */
    private static String plain(String id) {
        return id.startsWith("minecraft:") ? id.substring("minecraft:".length()) : id;
    }
}
