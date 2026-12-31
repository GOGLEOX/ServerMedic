package com.gogleox.servermedic.command;

import com.gogleox.servermedic.diagnostic.Scan;
import com.gogleox.servermedic.diagnostic.Spot;
import com.gogleox.servermedic.diagnostic.Tally;
import com.gogleox.servermedic.incident.Severity;
import com.gogleox.servermedic.remediation.AuditFile;
import com.gogleox.servermedic.remediation.Category;
import com.gogleox.servermedic.remediation.Execution;
import com.gogleox.servermedic.remediation.Plan;
import com.gogleox.servermedic.remediation.Protection;
import com.google.gson.JsonObject;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Words for previews, results and the audit log. */
final class CleanupText {
    private static final int NAMED = 3;
    /** From here on there is enough lying around for a cleanup to be worth a look. */
    private static final Map<String, Integer> MANY = Map.of(
            "minecraft:item", 2000, "minecraft:experience_orb", 1000, "minecraft:arrow", 500);
    private static final int CROWDED = 150;

    private CleanupText() {
    }

    /** What a category is called in a sentence. */
    static String things(Category category, long count) {
        boolean one = count == 1;
        return count + " " + switch (category) {
            case ITEMS -> one ? "pile of items" : "piles of items";
            case XP -> one ? "experience orb" : "experience orbs";
            case PROJECTILES -> one ? "arrow" : "arrows";
            case MOBS -> one ? "mob" : "mobs";
            case VEHICLES -> one ? "empty vehicle" : "empty vehicles";
            case ENTITIES -> one ? "entity" : "entities";
        };
    }

    static String title(Plan plan) {
        return "Preview " + plan.id() + ": " + switch (plan.act()) {
            case CLEAR -> plan.candidates().isEmpty() ? "nothing to remove"
                    : things(plan.category(), plan.candidates().size()) + " would be removed";
            case UNFORCE -> "stop keeping a chunk loaded";
            case SAVE -> "save the world";
        };
    }

    static List<Report.Line> preview(Plan plan) {
        List<Report.Line> lines = new ArrayList<>();
        lines.add(Report.Line.of("Where", plan.area().toString()));
        if (!plan.filter().toString().isEmpty()) {
            lines.add(Report.Line.of("Filter", plan.filter().toString()));
        }
        if (!plan.candidates().isEmpty()) {
            Map<String, Long> names = plan.candidates().stream().collect(Collectors.groupingBy(
                    candidate -> candidate.type().equals("minecraft:item")
                            ? candidate.mark().substring(0, candidate.mark().indexOf('*')) : candidate.type(),
                    Collectors.counting()));
            lines.add(top("Mostly", names));
        }
        if (!plan.kept().isEmpty()) {
            Map<String, Long> reasons = new HashMap<>();
            plan.kept().forEach((reason, count) -> reasons.put(reason.text(), (long) count));
            lines.add(top("Kept", reasons));
        }
        if (plan.partial() != null) {
            lines.add(new Report.Line("Incomplete", plan.partial(), Severity.WARNING,
                    "There may be more. Only what this preview found can be removed."));
        }
        return lines;
    }

    private static Report.Line top(String label, Map<String, Long> counts) {
        List<String> sorted = counts.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue(Comparator.reverseOrder())
                        .thenComparing(Map.Entry.comparingByKey()))
                .map(entry -> entry.getValue() + " " + entry.getKey()).toList();
        int more = sorted.size() - NAMED;
        return Report.Line.of(label, String.join(", ", sorted.subList(0, Math.min(NAMED, sorted.size())))
                + (more > 0 ? ", " + more + " more" : ""), String.join("\n", sorted));
    }

    /** One sentence about how an operation went. */
    static String result(Execution execution) {
        Plan plan = execution.plan();
        String why = execution.reason() == null ? "" : " It ended early: " + execution.reason() + ".";
        String done = switch (plan.act()) {
            case CLEAR -> "removed " + things(plan.category(), execution.removed()) + " of "
                    + plan.candidates().size() + ".";
            case UNFORCE -> execution.removed() == 1
                    ? "the chunk is released. The game unloads it once nothing else needs it."
                    : "the chunk was not released.";
            case SAVE -> execution.removed() == 1
                    ? "the world is saved. The game may still be writing in the background."
                    : "the world was not saved.";
        };
        return "Operation " + plan.id() + ": " + done + why;
    }

    /** What wasn't removed, or null if everything was. */
    static Report.Line leftOver(Execution execution) {
        Map<String, Long> skipped = new HashMap<>();
        execution.skipped().forEach((reason, count) -> skipped.put(reason, (long) count));
        if (execution.failed() > 0 && execution.plan().act() == Plan.Act.CLEAR) {
            skipped.put("failed, may be gone or not", (long) execution.failed());
        }
        int untouched = execution.plan().candidates().size() - execution.processed();
        if (untouched > 0) {
            skipped.put("not reached", (long) untouched);
        }
        return skipped.isEmpty() ? null : top("Not removed", skipped);
    }

    static String progress(Execution execution) {
        return "Operation " + execution.plan().id() + ", " + execution.plan().act().word() + " "
                + execution.plan().describe() + (execution.plan().act() == Plan.Act.CLEAR
                ? ", " + execution.processed() + " of " + execution.plan().candidates().size() : "");
    }

    /** One line of the audit history, with everything recorded shown when hovering over it. */
    static Report.Line entry(AuditFile.Entry entry, Instant now, UnaryOperator<String> names) {
        JsonObject line = entry.entry();
        String ago = Report.duration(Duration.between(AuditFile.at(line), now)) + " ago";
        String actor = names.apply(text(line, "actor"));
        String kind = AuditFile.kind(line);
        StringBuilder all = new StringBuilder(all(line));
        if (!kind.equals("intent")) {
            String reason = line.has("reason") ? ", " + text(line, "reason") : "";
            return new Report.Line(ago, kind.replace('_', ' ') + " by " + actor + reason, Severity.NONE, all.toString());
        }
        String what = "operation " + AuditFile.id(line) + " by " + actor + ", " + text(line, "action")
                + (line.has("category") ? " " + text(line, "category") : "");
        if (entry.outcome() == null) {
            return new Report.Line(ago, what + ", still running", Severity.NONE, all.toString());
        }
        JsonObject outcome = entry.outcome();
        all.append("\n\n").append(all(outcome));
        String state = text(outcome, "state");
        String result = state.equals("interrupted") ? "interrupted, result unknown"
                : line.has("category") ? "removed " + text(outcome, "removed") + " of " + text(line, "cap") + ", " + state
                : state;
        return new Report.Line(ago, what + ", " + result, state.equals("completed") ? Severity.NONE : Severity.WARNING,
                all.toString());
    }

    private static String text(JsonObject line, String name) {
        return line.has(name) ? line.get(name).getAsString() : Report.UNAVAILABLE;
    }

    private static String all(JsonObject line) {
        return line.entrySet().stream()
                .map(field -> field.getKey() + ": " + (field.getValue().isJsonPrimitive()
                        ? field.getValue().getAsString() : field.getValue()))
                .collect(Collectors.joining("\n"));
    }

    /**
     * A cleanup that may be worth a look.
     *
     * @param arguments what to put after {@code /medic clear preview}
     */
    record Suggestion(String text, String arguments) {
    }

    /** Based on a scan. It counts everything, so some of it may turn out to be protected. */
    static List<Suggestion> suggestions(Scan scan) {
        List<Suggestion> found = new ArrayList<>();
        scan.dimensions().forEach((dimension, tally) -> {
            for (Tally.Count count : tally.entities()) {
                Integer many = MANY.get(count.name());
                if (many != null && count.count() >= many) {
                    Category category = category(count.name());
                    found.add(new Suggestion(things(category, count.count()) + " in " + dimension,
                            category.word() + " dimension " + dimension));
                }
            }
        });
        for (Spot spot : scan.entitySpots()) {
            Category category = category(spot.mostly());
            if (category != null && spot.ofThat() >= CROWDED) {
                String chunk = spot.dimension() + " " + spot.x() + " " + spot.z();
                found.add(new Suggestion(spot.ofThat() + " " + spot.mostly() + " in chunk " + chunk,
                        category.word() + " chunk " + chunk + " type=" + spot.mostly()));
            }
        }
        return found;
    }

    /** The category that may remove a type, or null. */
    private static Category category(String type) {
        return Stream.of(Category.values())
                .filter(category -> category != Category.ENTITIES && category.types().contains(type))
                .findFirst().orElse(null);
    }

    static String reasons(List<Protection> reasons) {
        return reasons.stream().map(Protection::text).collect(Collectors.joining(", "));
    }
}
