package com.gogleox.servermedic.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReportFolderTest {
    private static final Instant TIME = Instant.parse("2026-06-01T10:20:30Z");

    @TempDir
    Path world;

    private Path folder() {
        return world.resolve("servermedic").resolve("reports");
    }

    private List<String> names() throws IOException {
        try (var files = Files.list(folder())) {
            return files.map(f -> f.getFileName().toString()).sorted().toList();
        }
    }

    @Test
    void writesBothFormsAndNeverOverwrites() throws IOException {
        ReportFolder reports = new ReportFolder(folder());
        assertEquals("report-20260601-102030", reports.write(TIME, "a", "{}", 50, 16));
        assertEquals("report-20260601-102030-2", reports.write(TIME, "b", "{}", 50, 16));
        assertEquals(4, names().size());
        assertEquals("a", Files.readString(folder().resolve("report-20260601-102030.txt")));
    }

    @Test
    void deletesOnlyItsOwnOldestReports() throws IOException {
        ReportFolder reports = new ReportFolder(folder());
        Files.createDirectories(folder());
        Files.writeString(folder().resolve("report-mine.txt"), "x");
        for (int i = 0; i < 5; i++) {
            reports.write(TIME.plusSeconds(i), "a", "{}", 2, 16);
        }
        assertEquals(List.of("report-20260601-102033.json", "report-20260601-102033.txt",
                "report-20260601-102034.json", "report-20260601-102034.txt", "report-mine.txt"), names());
    }

    @Test
    void refusesLargeReportsAndLinkedFolders() throws IOException {
        ReportFolder reports = new ReportFolder(folder());
        assertThrows(IOException.class, () -> reports.write(TIME, "x".repeat(17_000), "{}", 2, 16));

        Path elsewhere = Files.createDirectory(world.resolve("elsewhere"));
        Files.createDirectories(folder().getParent());
        Files.createSymbolicLink(folder(), elsewhere);
        assertThrows(IOException.class, () -> reports.write(TIME, "a", "{}", 2, 16));
        try (var files = Files.list(elsewhere)) {
            assertTrue(files.findAny().isEmpty());
        }
    }

    @Test
    void errorsDontRevealThePath() {
        ReportFolder reports = new ReportFolder(world.resolve("a").resolve("missing").resolve("\0bad".substring(1)));
        Exception e = assertThrows(IOException.class, () -> {
            Files.writeString(world.resolve("a"), "file");
            reports.write(TIME, "a", "{}", 2, 16);
        });
        assertTrue(!SnapshotFile.describe(e).contains(world.toString()));
    }
}
