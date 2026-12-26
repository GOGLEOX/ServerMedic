package com.gogleox.servermedic.config;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigFileTest {
    @TempDir
    Path dir;
    private Path world;
    private Path modpack;
    private Path file;

    @BeforeEach
    void paths() {
        world = dir.resolve("world/serverconfig");
        modpack = dir.resolve("defaultconfigs");
        file = world.resolve(ConfigFile.NAME);
    }

    @Test
    void firstStartWritesADefaultFileThatMatchesTheBuiltInDefaults() {
        ConfigResult result = ConfigFile.load(world, modpack);

        assertTrue(Files.isRegularFile(file));
        assertEquals(List.of(), result.errors());
        assertEquals(List.of(), result.warnings());

        MedicConfig written = result.config().orElseThrow();
        MedicConfig builtIn = ConfigParser.parse(Map.of()).config().orElseThrow();
        assertEquals(builtIn.monitoring(), written.monitoring());
        assertEquals(builtIn.alerts(), written.alerts());
        assertEquals(builtIn.incidents(), written.incidents());
        assertEquals(builtIn.diagnostics(), written.diagnostics());
        assertEquals(builtIn.resources(), written.resources());
        assertEquals(builtIn.storage(), written.storage());
        assertEquals(builtIn.permissions(), written.permissions());
        assertEquals(builtIn.remediation().protection(), written.remediation().protection());
        assertEquals(builtIn.remediation().automation(), written.remediation().automation());
        assertFalse(written.remediation().policies().get("conservative_items").enabled());
    }

    @Test
    void modpackDefaultIsUsedForANewWorldOnly() throws IOException {
        Files.createDirectories(modpack);
        Files.writeString(modpack.resolve(ConfigFile.NAME), "[monitoring]\nhistory_minutes = 90\n");
        assertEquals(90, ConfigFile.load(world, modpack).config().orElseThrow().monitoring().historyMinutes());

        Files.writeString(file, "[monitoring]\nhistory_minutes = 30\n");
        assertEquals(30, ConfigFile.load(world, modpack).config().orElseThrow().monitoring().historyMinutes());
    }

    @Test
    void invalidFilesAreRejectedAndLeftAlone() throws IOException {
        Files.createDirectories(world);
        for (byte[] content : List.of(
                "[monitoring\nbroken".getBytes(),
                "[alerts]\nwarning_tps = nan\n".getBytes(),
                "[permissions]\nconfigure_level = 0\n".getBytes(),
                new byte[] {(byte) 0xC3, (byte) 0x28},
                "#".repeat(300 * 1024).getBytes())) {
            Files.write(file, content);

            ConfigResult result = ConfigFile.load(world, modpack);

            assertTrue(result.config().isEmpty());
            assertFalse(result.errors().isEmpty());
            assertArrayEquals(content, Files.readAllBytes(file));
        }
    }

    @Test
    void unreadableLocationIsReportedWithoutItsPath() throws IOException {
        Files.writeString(dir.resolve("world"), "a file where the folder should be");

        ConfigResult result = ConfigFile.load(world, modpack);

        assertTrue(result.config().isEmpty());
        assertFalse(result.errors().get(0).contains(dir.toString()));
    }

    @Test
    void reloadReadsTheFileButNeverCreatesOne() throws IOException {
        assertTrue(ConfigFile.reload(world).config().isEmpty());
        assertFalse(Files.exists(file));

        ConfigFile.load(world, modpack);
        assertTrue(ConfigFile.reload(world).config().isPresent());
    }
}
