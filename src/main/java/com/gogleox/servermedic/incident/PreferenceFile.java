package com.gogleox.servermedic.incident;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** The text form of {@code preferences.json}. */
final class PreferenceFile {
    static final String NAME = "preferences.json";
    static final long MAX_BYTES = 4 * 1024 * 1024;
    private static final int SCHEMA = 1;

    private PreferenceFile() {
    }

    static byte[] write(Map<UUID, Preference> preferences) {
        JsonArray admins = new JsonArray();
        preferences.forEach((id, preference) -> {
            JsonObject admin = new JsonObject();
            admin.addProperty("uuid", id.toString());
            admin.addProperty("alerts", preference.subscribed());
            admin.addProperty("severity", preference.minimum().name());
            admin.addProperty("told_through", preference.toldThrough());
            admin.addProperty("read_through", preference.readThrough());
            JsonArray acknowledged = new JsonArray();
            preference.acknowledged().stream().sorted().forEach(acknowledged::add);
            admin.add("acknowledged", acknowledged);
            admins.add(admin);
        });
        JsonObject root = new JsonObject();
        root.addProperty("schema", SCHEMA);
        root.add("admins", admins);
        return (root + "\n").getBytes(StandardCharsets.UTF_8);
    }

    /**
     * @return null if a newer version of the mod wrote the file
     * @throws RuntimeException if the content is damaged
     */
    static Map<UUID, Preference> read(byte[] content) {
        JsonObject root = JsonParser.parseString(new String(content, StandardCharsets.UTF_8)).getAsJsonObject();
        if (root.get("schema").getAsInt() > SCHEMA) {
            return null;
        }
        Map<UUID, Preference> preferences = new LinkedHashMap<>();
        for (JsonElement element : root.getAsJsonArray("admins")) {
            JsonObject admin = element.getAsJsonObject();
            Set<Long> acknowledged = new HashSet<>();
            admin.getAsJsonArray("acknowledged").forEach(id -> acknowledged.add(id.getAsLong()));
            Severity minimum = Severity.valueOf(admin.get("severity").getAsString());
            preferences.put(UUID.fromString(admin.get("uuid").getAsString()), new Preference(
                    admin.get("alerts").getAsBoolean(),
                    minimum == Severity.CRITICAL ? minimum : Severity.WARNING,
                    admin.get("told_through").getAsLong(),
                    admin.get("read_through").getAsLong(),
                    acknowledged));
        }
        return preferences;
    }
}
