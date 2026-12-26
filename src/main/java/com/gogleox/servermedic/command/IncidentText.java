package com.gogleox.servermedic.command;

import com.gogleox.servermedic.command.Report.Line;
import com.gogleox.servermedic.incident.Event;
import com.gogleox.servermedic.incident.Incident;
import com.gogleox.servermedic.incident.Incident.Kind;
import com.gogleox.servermedic.incident.Incident.Levels;
import com.gogleox.servermedic.incident.Incidents;
import com.gogleox.servermedic.incident.Severity;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Describes incidents in words. */
final class IncidentText {
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.ROOT).withZone(ZoneOffset.UTC);

    private IncidentText() {
    }

    static Line alert(Event event) {
        Incident incident = event.incident();
        String text = switch (event.type()) {
            case OPENED -> title(incident) + ": " + worst(incident);
            case ESCALATED -> title(incident) + ", it got worse: " + worst(incident);
            case RECOVERED -> "Incident " + incident.id() + " is over. " + capital(incident.kind().label())
                    + " lasted " + Report.duration(incident.observed()) + ", " + worst(incident);
        };
        return new Line("Alert", text,
                event.type() == Event.Type.RECOVERED ? Severity.GOOD : incident.severity(), null);
    }

    static String summary(Incidents.Summary summary) {
        int count = summary.missed().size();
        StringBuilder text = new StringBuilder(count == 1 ? "1 incident" : count + " incidents")
                .append(" since you were last told");
        if (summary.critical() > 0) {
            text.append(", ").append(summary.critical()).append(" critical");
        }
        if (summary.open() > 0) {
            text.append(", ").append(summary.open()).append(" still going on");
        }
        text.append('.');
        if (summary.deleted() > 0) {
            text.append(" At least ").append(summary.deleted()).append(" older ones are no longer kept.");
        }
        return text.toString();
    }

    /** One line for the list. */
    static Line row(Incident incident, Instant now) {
        String end = switch (incident.state()) {
            case OPEN -> "still going on";
            case RECOVERED -> "lasted " + Report.duration(incident.observed());
            case INTERRUPTED -> "end unknown";
        };
        return new Line("#" + incident.id(), word(incident.severity()) + " " + incident.kind().label() + ", "
                + ago(incident.startedAt(), now) + ", " + end,
                incident.severity(), "Started " + TIME.format(incident.startedAt()) + ", " + worst(incident));
    }

    static List<Line> details(Incident incident) {
        List<Line> lines = new ArrayList<>();
        lines.add(new Line("Severity", word(incident.severity()), incident.severity(),
                "The worst it got, by the limits in the config at that time."));
        lines.add(Line.of("State", switch (incident.state()) {
            case OPEN -> "still going on";
            case RECOVERED -> "over";
            case INTERRUPTED -> "cut short, how it ended is unknown";
        }, "An incident is cut short when the server stops before it is over."));
        lines.add(Line.of("Started", TIME.format(incident.startedAt())));
        lines.add(Line.of("Last bad", TIME.format(incident.lastBadAt()) + ", " + Report.duration(incident.observed())
                + " measured", "Time that could not be measured isn't counted."));
        lines.add(Line.of("Before", levels(incident.before()), "The last healthy sample before it."));
        lines.add(Line.of("Worst", levels(incident.worst()), "The worst value of each, not always at the same moment."));
        lines.add(Line.of("Slowest tick", Report.number(incident.peakTick(), 1) + " ms"));
        lines.add(Line.of("After", levels(incident.after()), "The sample that ended it."));
        return lines;
    }

    static String title(Incident incident) {
        return capital(word(incident.severity())) + " " + incident.kind().label();
    }

    private static String worst(Incident incident) {
        Levels worst = incident.worst();
        if (incident.kind() == Kind.MEMORY) {
            return "up to " + (worst.heapPercent().isPresent() ? worst.heapPercent().getAsInt() + "%" : "N/A")
                    + " of the heap in use";
        }
        return "down to " + Report.number(worst.tps(), 1) + " TPS and "
                + Report.number(worst.tick(), 1) + " ms per tick";
    }

    private static String levels(Levels levels) {
        if (levels == null) {
            return Report.UNAVAILABLE;
        }
        return Report.number(levels.tps(), 1) + " TPS, " + Report.number(levels.tick(), 1) + " ms, heap "
                + (levels.heapPercent().isPresent() ? levels.heapPercent().getAsInt() + "%" : Report.UNAVAILABLE);
    }

    private static String ago(Instant then, Instant now) {
        // The clock may have been changed since, so a start in the future is shown as a date.
        return then.isAfter(now) ? TIME.format(then) : Report.duration(Duration.between(then, now)) + " ago";
    }

    static String word(Severity severity) {
        return severity.name().toLowerCase(Locale.ROOT);
    }

    private static String capital(String text) {
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }
}
