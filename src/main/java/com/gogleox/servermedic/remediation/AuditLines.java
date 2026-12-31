package com.gogleox.servermedic.remediation;

import com.google.gson.JsonObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Builds the lines of the audit log. They hold counts, never item contents or lists of entities. */
final class AuditLines {
    private final UUID session;
    private String config;

    AuditLines(UUID session) {
        this.session = session;
    }

    /** @param settings text that is the same for the same settings */
    void configure(String settings, int generation) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(settings.getBytes(StandardCharsets.UTF_8));
            config = HexFormat.of().formatHex(hash, 0, 8) + "/" + generation;
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private JsonObject line(String event, Instant now) {
        JsonObject line = new JsonObject();
        line.addProperty(AuditFile.KIND, event);
        line.addProperty("utc", now.toString());
        line.addProperty("session", session.toString());
        return line;
    }

    /** Something that isn't an operation, such as a refused confirmation or the emergency stop. */
    JsonObject event(String event, String actor, String reason, Instant now) {
        JsonObject line = line(event, now);
        line.addProperty("actor", actor);
        line.addProperty("config", config);
        if (reason != null) {
            line.addProperty("reason", reason);
        }
        return line;
    }

    JsonObject intent(Plan plan, JsonObject observed, Instant now) {
        JsonObject line = line(AuditFile.INTENT, now);
        line.addProperty("operation", plan.id());
        line.addProperty("action", plan.act().word());
        line.addProperty("actor", plan.owner());
        line.addProperty("reason", "asked for by hand");
        line.addProperty("config", config);
        line.addProperty("previewed_utc", plan.previewed().toString());
        if (plan.area() != null) {
            line.addProperty("scope", plan.area().toString());
        }
        if (plan.act() == Plan.Act.CLEAR) {
            line.addProperty("category", plan.category().word());
            line.addProperty("filter", plan.filter().toString());
            line.addProperty("cap", plan.candidates().size());
            JsonObject kept = new JsonObject();
            plan.kept().forEach((reason, count) -> kept.addProperty(reason.name().toLowerCase(Locale.ROOT), count));
            line.add("protected", kept);
            if (plan.partial() != null) {
                line.addProperty("partial", plan.partial());
            }
        }
        line.add("observed", observed);
        return line;
    }

    JsonObject outcome(Execution execution, JsonObject observed, Instant now) {
        JsonObject line = line(AuditFile.OUTCOME, now);
        line.addProperty("operation", execution.plan().id());
        line.addProperty("state", execution.state().name().toLowerCase(Locale.ROOT));
        if (execution.reason() != null) {
            line.addProperty("reason", execution.reason());
        }
        if (execution.started() != null) {
            line.addProperty("started_utc", execution.started().toString());
        }
        line.addProperty("processed", execution.processed());
        line.addProperty("removed", execution.removed());
        line.addProperty("failed", execution.failed());
        JsonObject skipped = new JsonObject();
        for (Map.Entry<String, Integer> skip : execution.skipped().entrySet()) {
            skipped.addProperty(skip.getKey(), skip.getValue());
        }
        line.add("skipped", skipped);
        line.add("observed", observed);
        // Each removal was checked as it happened. Whether the server runs better was not.
        line.addProperty("verification", execution.failed() == 0 ? "removals checked" : "unknown for failed ones");
        return line;
    }

    /** For an operation of an earlier run that has no outcome. What it did before the crash isn't known. */
    JsonObject interrupted(JsonObject intent, Instant now) {
        JsonObject line = line(AuditFile.OUTCOME, now);
        line.addProperty("operation", AuditFile.id(intent));
        line.addProperty("state", "interrupted");
        line.addProperty("reason", "the server stopped before the result was saved");
        line.addProperty("verification", "unknown");
        return line;
    }
}
