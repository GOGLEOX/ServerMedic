package com.gogleox.servermedic.incident;

import com.gogleox.servermedic.incident.Incident.Kind;
import com.gogleox.servermedic.incident.Incident.Levels;
import com.gogleox.servermedic.incident.Incident.State;
import com.gogleox.servermedic.storage.LocalFiles;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * {@code incidents.jsonl}: a header line, then one line per saved state of an incident. The last line
 * of an incident counts. Only the place of each line is kept in memory. After {@link #load} it is used
 * on the disk thread only.
 */
final class IncidentFile {
    static final String NAME = "incidents.jsonl";
    private static final long MAX_BYTES = 16 * 1024 * 1024;
    /** Incidents take about 500 bytes. */
    private static final int MAX_LINE = 4096;
    private static final int SCHEMA = 1;

    private record Line(long offset, int length) {
    }

    /**
     * @param nextId       the first number that was never used
     * @param lines        lines with an incident on them, including outdated ones
     * @param damagedLines lines that could not be read
     * @param newerSchema  true if a newer version of the mod wrote the file. Nothing is read then
     */
    record Loaded(long nextId, int lines, int damagedLines, boolean newerSchema) {
        static final Loaded NOTHING = new Loaded(1, 0, 0, false);
    }

    private final Path file;
    private final Map<Long, Line> places = new HashMap<>();
    /** Where the last complete line ends. Anything after it is left from a failed write. */
    private long end;

    IncidentFile(Path file) {
        this.file = file;
    }

    /** Goes through the file once. A damaged line only costs what is on it. */
    Loaded load(Consumer<Incident> each) throws IOException {
        if (!LocalFiles.check(file, MAX_BYTES)) {
            return Loaded.NOTHING;
        }
        long nextId = 1;
        int lines = 0;
        int damaged = 0;
        boolean first = true;
        try (InputStream in = new BufferedInputStream(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS))) {
            byte[] buffer = new byte[MAX_LINE];
            long start = 0;
            int length;
            while ((length = readLine(in, buffer)) >= 0) {
                String text = new String(buffer, 0, Math.min(length, MAX_LINE), StandardCharsets.UTF_8);
                try {
                    JsonObject json = JsonParser.parseString(text).getAsJsonObject();
                    if (first && json.has("schema")) {
                        if (json.get("schema").getAsInt() > SCHEMA) {
                            return new Loaded(1, 0, 0, true);
                        }
                        nextId = Math.max(nextId, json.get("next_id").getAsLong());
                    } else {
                        Incident incident = fromJson(json);
                        damaged += first ? 1 : 0;
                        lines++;
                        nextId = Math.max(nextId, incident.id() + 1);
                        places.put(incident.id(), new Line(start, length));
                        each.accept(incident);
                    }
                } catch (RuntimeException e) {
                    damaged++;
                }
                first = false;
                start += length + 1L;
            }
            end = start;
        }
        if (first) {
            damaged++;
        } else if (end > Files.size(file)) {
            // The last line has no line break, so whatever is written next would run into it.
            damaged = Math.max(1, damaged);
        }
        return new Loaded(nextId, lines, damaged, false);
    }

    /** @return the full length of the line, of which only the start fits in the buffer, or -1 at the end */
    private static int readLine(InputStream in, byte[] buffer) throws IOException {
        int length = 0;
        int next;
        while ((next = in.read()) >= 0 && next != '\n') {
            if (length < buffer.length) {
                buffer[length] = (byte) next;
            }
            length++;
        }
        return next < 0 && length == 0 ? -1 : length;
    }

    /** Adds lines at the end. If that fails, the next try writes over what was left behind. */
    void append(Collection<Incident> incidents, long nextId) throws IOException {
        LocalFiles.createFolder(file.getParent());
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS)) {
            if (end > 0 && channel.size() == end - 1) {
                write(channel, new byte[] {'\n'}, end - 1);
            }
            if (channel.size() < end || end == 0) {
                // New, or somebody removed it while the server was running.
                places.clear();
                end = 0;
            }
            channel.truncate(end);
            long at = end;
            if (at == 0) {
                at = write(channel, header(nextId), at);
            }
            Map<Long, Line> added = new HashMap<>();
            for (Incident incident : incidents) {
                byte[] line = bytes(incident.toJson());
                added.put(incident.id(), new Line(at, line.length - 1));
                at = write(channel, line, at);
            }
            channel.force(true);
            end = at;
            places.putAll(added);
        }
    }

    /** Rewrites the file with only the newest line of the incidents to keep, copying one at a time. */
    void compact(Set<Long> keep, long nextId) throws IOException {
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        Path temporary = file.resolveSibling(NAME + ".tmp");
        Files.deleteIfExists(temporary);
        Map<Long, Line> moved = new HashMap<>();
        long at;
        try (FileChannel from = open();
             FileChannel to = FileChannel.open(temporary, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            at = write(to, header(nextId), 0);
            for (long id : new TreeSet<>(places.keySet())) {
                if (keep.contains(id)) {
                    Line old = places.get(id);
                    byte[] line = new byte[old.length() + 1];
                    read(from, line, old);
                    moved.put(id, new Line(at, old.length()));
                    at = write(to, line, at);
                }
            }
            to.force(true);
        }
        LocalFiles.moveOver(temporary, file);
        places.clear();
        places.putAll(moved);
        end = at;
    }

    /** The incidents with these numbers, leaving out any that can't be found or read. */
    List<Incident> read(Collection<Long> ids) throws IOException {
        List<Incident> found = new ArrayList<>();
        try (FileChannel channel = open()) {
            for (long id : ids) {
                Line place = places.get(id);
                if (place == null) {
                    continue;
                }
                byte[] line = new byte[place.length()];
                read(channel, line, place);
                try {
                    Incident incident = fromJson(JsonParser.parseString(new String(line, StandardCharsets.UTF_8))
                            .getAsJsonObject());
                    if (incident.id() == id) {
                        found.add(incident);
                    }
                } catch (RuntimeException e) {
                    // Changed behind our back. The next start sorts it out and keeps a copy.
                    continue;
                }
            }
        }
        return found;
    }

    private FileChannel open() throws IOException {
        return FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
    }

    private static void read(FileChannel channel, byte[] into, Line place) throws IOException {
        ByteBuffer buffer = ByteBuffer.wrap(into);
        while (buffer.hasRemaining()) {
            if (channel.read(buffer, place.offset() + buffer.position()) < 0) {
                throw new IOException("the file is shorter than expected");
            }
        }
    }

    private static long write(FileChannel channel, byte[] content, long at) throws IOException {
        ByteBuffer buffer = ByteBuffer.wrap(content);
        while (buffer.hasRemaining()) {
            channel.write(buffer, at + buffer.position());
        }
        return at + content.length;
    }

    private static byte[] header(long nextId) {
        JsonObject header = new JsonObject();
        header.addProperty("schema", SCHEMA);
        header.addProperty("next_id", nextId);
        return bytes(header);
    }

    private static byte[] bytes(JsonObject json) {
        return (json + "\n").getBytes(StandardCharsets.UTF_8);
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
