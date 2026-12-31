package com.gogleox.servermedic.remediation;

import com.gogleox.servermedic.storage.LocalFiles;
import com.gogleox.servermedic.storage.SnapshotFile;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.concurrent.Executor;

/**
 * Whether everything that changes the world is stopped. It is kept in {@code remediation.json}, so a
 * restart doesn't release it. The file also names the newest audit file, which shows if one went missing.
 */
final class StopSwitch {
    static final String NAME = "remediation.json";
    private static final int SCHEMA = 1;
    private static final long MAX_BYTES = 64 * 1024;

    /** @param by who stopped it, or null if Server Medic did */
    record Stop(String reason, String by, Instant since) {
    }

    private final SnapshotFile file;
    private Stop stop;
    private int auditFile;
    private boolean found;
    private boolean newer;

    StopSwitch(Path folder, Executor disk) {
        Path path = folder.resolve(NAME);
        file = new SnapshotFile(path, disk);
        try {
            byte[] content = LocalFiles.read(path, MAX_BYTES);
            if (content != null) {
                found = true;
                read(JsonParser.parseString(new String(content, StandardCharsets.UTF_8)).getAsJsonObject());
            }
        } catch (IOException | RuntimeException e) {
            stop = new Stop("the file " + NAME + " could not be read", null, Instant.now());
            try {
                LocalFiles.keepDamaged(path);
            } catch (IOException copy) {
                file.attempts().block("a damaged file could not be copied");
            }
        }
    }

    private void read(JsonObject json) {
        if (json.get("schema").getAsInt() > SCHEMA) {
            newer = true;
            file.attempts().block("a newer version of Server Medic wrote it");
            return;
        }
        auditFile = json.get("audit_file").getAsInt();
        if (json.get("stopped").getAsBoolean()) {
            stop = new Stop(json.get("reason").getAsString(), json.has("by") ? json.get("by").getAsString() : null,
                    Instant.parse(json.get("since_utc").getAsString()));
        }
    }

    /** Null while work is allowed. */
    Stop current() {
        return stop;
    }

    /** Whether there was a file at all when the server started. */
    boolean found() {
        return found;
    }

    boolean newer() {
        return newer;
    }

    int auditFile() {
        return auditFile;
    }

    void set(Stop next, long now) {
        stop = next;
        save(now);
    }

    void auditFile(int newest, long now) {
        if (newest != auditFile) {
            auditFile = newest;
            save(now);
        }
    }

    /** Makes sure the file is there before the first audit file, since one without the other means trouble. */
    void prepare(long now) {
        if (!found) {
            save(now);
        }
    }

    private void save(long now) {
        found = true;
        JsonObject json = new JsonObject();
        json.addProperty("schema", SCHEMA);
        json.addProperty("stopped", stop != null);
        if (stop != null) {
            json.addProperty("reason", stop.reason());
            if (stop.by() != null) {
                json.addProperty("by", stop.by());
            }
            json.addProperty("since_utc", stop.since().toString());
        }
        json.addProperty("audit_file", auditFile);
        byte[] content = (json + "\n").getBytes(StandardCharsets.UTF_8);
        file.save(() -> content, now);
    }

    String problem() {
        return file.attempts().problem();
    }

    void update(long now) {
        file.update(now);
    }

    void finish(long now) {
        file.finish(now);
    }
}
