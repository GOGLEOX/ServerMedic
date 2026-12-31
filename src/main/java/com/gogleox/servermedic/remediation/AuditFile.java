package com.gogleox.servermedic.remediation;

import com.gogleox.servermedic.storage.LocalFiles;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * {@code audit/audit-000001.jsonl} and so on: a header line, then one line per event. Lines are only
 * ever added, and old files are deleted as a whole. After the first {@link #open} it is used on the
 * disk thread only.
 */
public final class AuditFile {
    static final int SCHEMA = 1;
    /** Where every line says what it is. */
    static final String KIND = "event";
    /** An operation is about to start. */
    static final String INTENT = "intent";
    /** How the operation with the same ID ended. */
    static final String OUTCOME = "outcome";

    private static final Pattern NAME = Pattern.compile("audit-(\\d{6})\\.jsonl");
    private static final long MAX_BYTES = 16 * 1024 * 1024;
    private static final int MAX_LINE = 8192;

    /** @param first when its first line was written */
    private record Part(int lines, int entries, Instant first, Instant last) {
    }

    /**
     * @param newest     number of the newest file, 0 if there is none
     * @param nextId     the first operation number that was never used
     * @param unfinished intents without an outcome
     * @param outcomes   every outcome of the last hour
     * @param problem    null if everything could be read
     * @param unusable   true if nothing may be written, because a newer version wrote it or it can't be read
     */
    record Opened(int newest, long nextId, List<JsonObject> unfinished, List<JsonObject> outcomes, String problem,
                  boolean unusable) {
    }

    private final Path folder;
    private final TreeMap<Integer, Part> parts = new TreeMap<>();
    private final Map<Long, JsonObject> open = new HashMap<>();
    private volatile int maximumLines;
    private volatile int retentionDays;
    private boolean unusable;
    private long end;

    AuditFile(Path folder) {
        this.folder = folder;
    }

    void limits(int records, int days) {
        maximumLines = records;
        retentionDays = days;
    }

    /** Goes through every file. A damaged one is copied, and only the lines that can be read stay in it. */
    Opened open(Instant now) {
        parts.clear();
        open.clear();
        unusable = false;
        List<JsonObject> recent = new ArrayList<>();
        long nextId = 1;
        String problem = null;
        try {
            int previous = 0;
            for (int number : numbers()) {
                Path file = file(number);
                List<JsonObject> lines = new ArrayList<>();
                boolean damaged = read(file, lines);
                if (damaged) {
                    LocalFiles.keepDamaged(file);
                    LocalFiles.replace(file, content(lines));
                    problem = "part of the audit log could not be read";
                }
                if (previous > 0 && number != previous + 1) {
                    problem = "a file of the audit log is missing";
                }
                previous = number;
                Part part = new Part(0, 0, now, now);
                for (JsonObject line : lines) {
                    part = with(part, line);
                    nextId = Math.max(nextId, id(line) + 1);
                    if (OUTCOME.equals(kind(line)) && at(line).isAfter(now.minus(Duration.ofHours(1)))) {
                        recent.add(line);
                    }
                }
                parts.put(number, part);
                end = Files.size(file);
            }
            return new Opened(newest(), nextId, List.copyOf(open.values()), recent, problem, false);
        } catch (NewerSchema e) {
            unusable = true;
            return new Opened(newest(), nextId, List.of(), List.of(),
                    "a newer version of Server Medic wrote the audit log", true);
        } catch (IOException | RuntimeException e) {
            unusable = true;
            return new Opened(newest(), nextId, List.of(), List.of(), "the audit log can't be read", true);
        }
    }

    private static final class NewerSchema extends IOException {
        private static final long serialVersionUID = 1;
    }

    private List<Integer> numbers() throws IOException {
        if (Files.notExists(folder, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        if (Files.isSymbolicLink(folder)) {
            throw new IOException("folder is a link");
        }
        try (Stream<Path> files = Files.list(folder)) {
            return files.map(file -> NAME.matcher(file.getFileName().toString()))
                    .filter(Matcher::matches)
                    .map(name -> Integer.parseInt(name.group(1)))
                    .sorted().toList();
        }
    }

    private Path file(int number) {
        return folder.resolve(String.format(Locale.ROOT, "audit-%06d.jsonl", number));
    }

    /** @return whether any part of it could not be read */
    private static boolean read(Path file, List<JsonObject> lines) throws IOException {
        if (!LocalFiles.check(file, MAX_BYTES)) {
            throw new IOException("the file is gone");
        }
        boolean damaged = false;
        boolean header = true;
        long length = 0;
        try (InputStream in = new BufferedInputStream(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS))) {
            byte[] buffer = new byte[MAX_LINE];
            int size;
            while ((size = LocalFiles.readLine(in, buffer)) >= 0) {
                length += size + 1L;
                try {
                    if (size > MAX_LINE) {
                        throw new IllegalArgumentException("line is too long");
                    }
                    JsonObject line = JsonParser.parseString(new String(buffer, 0, size, StandardCharsets.UTF_8))
                            .getAsJsonObject();
                    if (header) {
                        header = false;
                        int schema = line.get("schema").getAsInt();
                        if (schema > SCHEMA) {
                            throw new NewerSchema();
                        }
                        damaged |= schema < 1;
                    } else {
                        // Fails here rather than later if one of them is missing.
                        kind(line);
                        at(line);
                        if (id(line) == 0 && (kind(line).equals(INTENT) || kind(line).equals(OUTCOME))) {
                            throw new IllegalArgumentException("no operation");
                        }
                        lines.add(line);
                    }
                } catch (RuntimeException e) {
                    header = false;
                    damaged = true;
                }
            }
        }
        // Without a line break at the end, the last line may be incomplete.
        return damaged || header || length != Files.size(file);
    }

    private Part with(Part part, JsonObject line) {
        boolean outcome = OUTCOME.equals(kind(line));
        if (outcome) {
            open.remove(id(line));
        } else if (INTENT.equals(kind(line))) {
            open.put(id(line), line);
        }
        return new Part(part.lines() + 1, part.entries() + (outcome ? 0 : 1),
                part.lines() == 0 ? at(line) : part.first(), at(line));
    }

    /** Adds lines and waits until they are on disk. If it fails, none of them count. */
    void append(List<JsonObject> lines) throws IOException {
        if (unusable) {
            throw new IOException("the audit log can't be used");
        }
        LocalFiles.createFolder(folder.getParent());
        LocalFiles.createFolder(folder);
        Instant now = at(lines.get(lines.size() - 1));
        if (parts.isEmpty() || open.isEmpty() && full(parts.lastEntry().getValue(), now)) {
            byte[] content = content(lines);
            int number = newest() + 1;
            LocalFiles.create(file(number), content);
            LocalFiles.syncFolder(folder);
            end = content.length;
            parts.put(number, new Part(0, 0, now, now));
        } else {
            try (FileChannel channel = FileChannel.open(file(newest()), StandardOpenOption.WRITE,
                    LinkOption.NOFOLLOW_LINKS)) {
                if (channel.size() < end) {
                    throw new IOException("the audit log was changed while the server was running");
                }
                // Drops what a failed write may have left behind.
                channel.truncate(end);
                long at = LocalFiles.write(channel, bytes(lines), end);
                channel.force(true);
                end = at;
            }
        }
        for (JsonObject line : lines) {
            parts.put(newest(), with(parts.lastEntry().getValue(), line));
        }
        deleteOld(now);
    }

    /** Files hold a tenth of what is kept, so that deleting the oldest one doesn't take much with it. */
    private boolean full(Part part, Instant now) {
        return part.lines() >= Math.min(1000, Math.max(10, maximumLines / 10))
                || part.first().isBefore(now.minus(Duration.ofHours(Math.max(24, retentionDays * 24L / 10))));
    }

    /** The newest file always stays, and with it every operation that is still running. */
    private void deleteOld(Instant now) throws IOException {
        int total = parts.values().stream().mapToInt(Part::lines).sum();
        while (parts.size() > 1 && (total > maximumLines
                || parts.firstEntry().getValue().last().isBefore(now.minus(Duration.ofDays(retentionDays))))) {
            Files.deleteIfExists(file(parts.firstKey()));
            total -= parts.pollFirstEntry().getValue().lines();
        }
    }

    int newest() {
        return parts.isEmpty() ? 0 : parts.lastKey();
    }

    /**
     * @param entry   an intent or anything else that isn't an outcome
     * @param outcome how it ended, or null
     */
    public record Entry(JsonObject entry, JsonObject outcome) {
    }

    /** @param total how many entries there are on all pages */
    public record Entries(List<Entry> shown, int total) {
    }

    /** Entries from the newest to the oldest. */
    Entries entries(int skip, int most) throws IOException {
        List<Entry> found = new ArrayList<>();
        int total = 0;
        for (Map.Entry<Integer, Part> part : parts.descendingMap().entrySet()) {
            int here = part.getValue().entries();
            if (total + here > skip && total < skip + most) {
                List<Entry> entries = entriesOf(part.getKey());
                for (int i = Math.max(0, skip - total); i < entries.size() && found.size() < most; i++) {
                    found.add(entries.get(i));
                }
            }
            total += here;
        }
        return new Entries(found, total);
    }

    private List<Entry> entriesOf(int number) throws IOException {
        List<JsonObject> lines = new ArrayList<>();
        read(file(number), lines);
        Map<Long, JsonObject> outcomes = new HashMap<>();
        List<Entry> entries = new ArrayList<>();
        for (JsonObject line : lines) {
            if (OUTCOME.equals(kind(line))) {
                outcomes.put(id(line), line);
            }
        }
        for (JsonObject line : lines) {
            if (!OUTCOME.equals(kind(line))) {
                entries.add(new Entry(line, INTENT.equals(kind(line)) ? outcomes.get(id(line)) : null));
            }
        }
        Collections.reverse(entries);
        return entries;
    }

    public static String kind(JsonObject line) {
        return line.get(KIND).getAsString();
    }

    public static Instant at(JsonObject line) {
        return Instant.parse(line.get("utc").getAsString());
    }

    /** @return 0 for events that don't belong to an operation */
    public static long id(JsonObject line) {
        return line.has("operation") ? line.get("operation").getAsLong() : 0;
    }

    private static byte[] content(List<JsonObject> lines) {
        JsonObject header = new JsonObject();
        header.addProperty("schema", SCHEMA);
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        content.writeBytes(bytes(List.of(header)));
        content.writeBytes(bytes(lines));
        return content.toByteArray();
    }

    private static byte[] bytes(List<JsonObject> lines) {
        StringBuilder text = new StringBuilder();
        lines.forEach(line -> text.append(line).append('\n'));
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }
}
