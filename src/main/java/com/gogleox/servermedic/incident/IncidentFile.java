package com.gogleox.servermedic.incident;

import com.gogleox.servermedic.incident.Incident.Kind;
import com.gogleox.servermedic.incident.Incident.Levels;
import com.gogleox.servermedic.incident.Incident.State;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.TreeMap;
import java.util.UUID;

/**
 * The text form of {@code incidents.jsonl}: a header line, then one incident per line. A damaged line
 * only costs that one incident.
 */
final class IncidentFile {
    static final String NAME = "incidents.jsonl";
    static final long MAX_BYTES = 16 * 1024 * 1024;
    private static final int SCHEMA = 1;

    /**
     * @param damagedLines lines that could not be read
     * @param newerSchema  true if a newer version of the mod wrote the file. Nothing is read then
     */
    record Loaded(List<Incident> incidents, long nextId, int damagedLines, boolean newerSchema) {
    }

    private IncidentFile() {
    }

    static byte[] write(List<Incident> incidents, long nextId) {
        StringBuilder text = new StringBuilder();
        JsonObject header = new JsonObject();
        header.addProperty("schema", SCHEMA);
        header.addProperty("next_id", nextId);
        text.append(header).append('\n');
        incidents.forEach(incident -> text.append(incident.toJson()).append('\n'));
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }

    static Loaded read(byte[] content) {
        String[] lines = new String(content, StandardCharsets.UTF_8).split("\n");
        TreeMap<Long, Incident> incidents = new TreeMap<>();
        long nextId = 1;
        int damaged = 0;
        int first = 0;
        try {
            JsonObject header = JsonParser.parseString(lines[0]).getAsJsonObject();
            if (header.get("schema").getAsInt() > SCHEMA) {
                return new Loaded(List.of(), 1, 0, true);
            }
            nextId = Math.max(1, header.get("next_id").getAsLong());
            first = 1;
        } catch (RuntimeException e) {
            damaged++;
            // If the header is the line that is missing, the first line may be an incident.
            first = lines[0].contains("\"kind\"") ? 0 : 1;
        }
        for (int i = first; i < lines.length; i++) {
            try {
                Incident incident = fromJson(JsonParser.parseString(lines[i]).getAsJsonObject());
                incidents.put(incident.id(), incident);
                nextId = Math.max(nextId, incident.id() + 1);
            } catch (RuntimeException e) {
                damaged++;
            }
        }
        return new Loaded(new ArrayList<>(incidents.values()), nextId, damaged, false);
    }

    private static Incident fromJson(JsonObject json) {
        long id = json.get("id").getAsLong();
        Severity severity = Severity.valueOf(json.get("severity").getAsString());
        long observed = json.get("observed_ms").getAsLong();
        Levels worst = levels(json.get("worst"));
        if (id < 1 || id == Long.MAX_VALUE || observed < 0 || worst == null
                || severity.compareTo(Severity.WARNING) < 0) {
            throw new IllegalArgumentException("value out of range");
        }
        return new Incident(id,
                UUID.fromString(json.get("session").getAsString()),
                Kind.valueOf(json.get("kind").getAsString()),
                severity,
                State.valueOf(json.get("state").getAsString()),
                Instant.parse(json.get("started_utc").getAsString()),
                Instant.parse(json.get("last_bad_utc").getAsString()),
                Duration.ofMillis(observed),
                levels(json.get("before")),
                worst,
                finite(json.get("peak_tick_ms")),
                levels(json.get("after")));
    }

    private static Levels levels(JsonElement element) {
        if (element == null) {
            return null;
        }
        JsonObject json = element.getAsJsonObject();
        JsonElement heap = json.get("heap_percent");
        return new Levels(finite(json.get("tps")), finite(json.get("tick_ms")),
                heap == null ? OptionalInt.empty() : OptionalInt.of(heap.getAsInt()));
    }

    private static double finite(JsonElement element) {
        double value = element.getAsDouble();
        if (!Double.isFinite(value) || value < 0) {
            throw new IllegalArgumentException("value out of range");
        }
        return value;
    }
}
