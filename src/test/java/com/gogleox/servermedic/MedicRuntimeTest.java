package com.gogleox.servermedic;

import com.gogleox.servermedic.budget.Job;
import com.gogleox.servermedic.budget.WorkScheduler;
import com.gogleox.servermedic.config.ConfigFile;
import com.gogleox.servermedic.config.ConfigResult;
import com.gogleox.servermedic.diagnostic.LoadedChunks;
import com.gogleox.servermedic.diagnostic.Scans;
import com.gogleox.servermedic.diagnostic.WorldReader;
import com.gogleox.servermedic.monitor.Monitor;
import com.gogleox.servermedic.monitor.WorldReading;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MedicRuntimeTest {
    @TempDir
    Path dir;
    private final Queue<Runnable> disk = new ArrayDeque<>();
    private final Queue<Runnable> serverThread = new ArrayDeque<>();
    private final List<ConfigResult> results = new ArrayList<>();
    private boolean allowed = true;
    private MedicRuntime runtime;

    @BeforeEach
    void start() {
        runtime = MedicRuntime.start("1", dir, dir.resolve("none"), dir.resolve("data"), () -> new WorldReading(0, List.of()),
                new Scans(new LoadedChunks(), (dimension, x, z, visitor) -> WorldReader.Found.UNLOADED, System::nanoTime),
                null);
    }

    private boolean reload() {
        return runtime.reload(disk::add, serverThread::add, () -> allowed, results::add);
    }

    private void finish() {
        while (!disk.isEmpty()) {
            disk.poll().run();
        }
        while (!serverThread.isEmpty()) {
            serverThread.poll().run();
        }
    }

    private void write(String toml) throws IOException {
        Files.writeString(dir.resolve(ConfigFile.NAME), toml);
    }

    @Test
    void validFileIsSwappedInAndHistoryIsKept() throws IOException {
        Monitor monitor = runtime.monitor();
        write("[permissions]\nview_level = 3\n");
        assertTrue(reload());
        assertEquals(2, runtime.config().permissions().view());

        finish();
        assertEquals(3, runtime.config().permissions().view());
        assertSame(monitor, runtime.monitor());
        assertTrue(results.get(0).config().isPresent());
    }

    @Test
    void changedMonitoringStartsNewHistory() throws IOException {
        Monitor monitor = runtime.monitor();
        write("[monitoring]\nhistory_minutes = 30\n");
        reload();
        finish();
        assertNotSame(monitor, runtime.monitor());
        assertEquals(360, runtime.monitor().samplesKept());
    }

    @Test
    void invalidOrMissingFileChangesNothing() throws IOException {
        WorkScheduler scheduler = runtime.scheduler();
        write("[permissions]\nview_level = 3\nconfigure_level = 1\n");
        reload();
        finish();
        Files.delete(dir.resolve(ConfigFile.NAME));
        reload();
        finish();

        assertEquals(2, results.size());
        assertTrue(results.stream().allMatch(r -> r.config().isEmpty()));
        assertEquals(2, runtime.config().permissions().view());
        assertSame(scheduler, runtime.scheduler());
    }

    @Test
    void waitingWorkIsDroppedOnReload() {
        boolean[] dropped = {false};
        runtime.scheduler().submit(new Job() {
            @Override
            public boolean step() {
                return false;
            }

            @Override
            public void abandoned() {
                dropped[0] = true;
            }
        });
        reload();
        finish();
        assertTrue(dropped[0]);
    }

    @Test
    void onlyOneReloadRunsAtATime() {
        assertTrue(reload());
        assertFalse(reload());
        finish();
        assertTrue(reload());
    }

    @Test
    void losingPermissionOrStoppingMeanwhileCancelsIt() throws IOException {
        write("[permissions]\nview_level = 3\n");
        reload();
        allowed = false;
        finish();
        assertEquals(2, runtime.config().permissions().view());
        assertTrue(results.get(0).config().isEmpty());

        allowed = true;
        reload();
        runtime.stop();
        finish();
        assertEquals(1, results.size());
        assertEquals(2, runtime.config().permissions().view());
    }

    @Test
    void reloadRepairsARejectedConfig() throws IOException {
        write("broken");
        runtime = MedicRuntime.start("1", dir, dir.resolve("none"), dir.resolve("data"), () -> new WorldReading(0, List.of()),
                new Scans(new LoadedChunks(), (dimension, x, z, visitor) -> WorldReader.Found.UNLOADED, System::nanoTime),
                null);
        assertFalse(runtime.configValid());
        assertEquals(4, runtime.config().permissions().view());

        write("");
        reload();
        finish();
        assertTrue(runtime.configValid());
        assertEquals(2, runtime.config().permissions().view());
    }
}
