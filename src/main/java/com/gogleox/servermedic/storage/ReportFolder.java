package com.gogleox.servermedic.storage;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Stores reports as a text and a JSON file with the same name, and deletes the oldest beyond a limit. */
public final class ReportFolder {
    private static final DateTimeFormatter STAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);
    /** Only files with names like these are ever deleted. */
    private static final Pattern OURS = Pattern.compile("report-\\d{8}-\\d{6}(-\\d+)?\\.(json|txt)");
    private static final int MAX_SAME_SECOND = 20;

    private final Path folder;

    public ReportFolder(Path folder) {
        this.folder = folder;
    }

    /**
     * Runs on the disk thread.
     *
     * @return the name of the report, without the endings
     */
    public String write(Instant created, String text, String json, int maximumReports, int maximumKib)
            throws IOException {
        byte[] textBytes = text.getBytes(StandardCharsets.UTF_8);
        byte[] jsonBytes = json.getBytes(StandardCharsets.UTF_8);
        if (textBytes.length + jsonBytes.length > maximumKib * 1024L) {
            throw new IOException("the report is larger than storage.maximum_report_kib");
        }
        LocalFiles.createFolder(folder.getParent());
        LocalFiles.createFolder(folder);
        deleteOldest(maximumReports - 1);

        String base = "report-" + STAMP.format(created);
        for (int i = 1; i <= MAX_SAME_SECOND; i++) {
            String name = i == 1 ? base : base + "-" + i;
            Path jsonFile = folder.resolve(name + ".json");
            try {
                LocalFiles.create(jsonFile, jsonBytes);
            } catch (FileAlreadyExistsException e) {
                continue;
            }
            try {
                LocalFiles.create(folder.resolve(name + ".txt"), textBytes);
            } catch (IOException e) {
                Files.deleteIfExists(jsonFile);
                throw e;
            }
            return name;
        }
        throw new IOException("too many reports at once");
    }

    private void deleteOldest(int keep) throws IOException {
        List<String> reports;
        try (Stream<Path> files = Files.list(folder)) {
            reports = files.map(file -> file.getFileName().toString())
                    .filter(name -> OURS.matcher(name).matches())
                    .map(name -> name.substring(0, name.lastIndexOf('.')))
                    .distinct()
                    .sorted()
                    .toList();
        }
        for (String name : reports.subList(0, Math.max(0, reports.size() - keep))) {
            Files.deleteIfExists(folder.resolve(name + ".json"));
            Files.deleteIfExists(folder.resolve(name + ".txt"));
        }
    }
}
