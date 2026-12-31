package com.gogleox.servermedic;

import com.gogleox.servermedic.budget.WorkScheduler;
import com.gogleox.servermedic.config.ConfigFile;
import com.gogleox.servermedic.config.ConfigResult;
import com.gogleox.servermedic.config.MedicConfig;
import com.gogleox.servermedic.diagnostic.Scans;
import com.gogleox.servermedic.incident.Event;
import com.gogleox.servermedic.incident.Incidents;
import com.gogleox.servermedic.intelligence.Analysis;
import com.gogleox.servermedic.intelligence.Evidence;
import com.gogleox.servermedic.log.EventLog;
import com.gogleox.servermedic.log.FailureLog;
import com.gogleox.servermedic.monitor.JvmProbe;
import com.gogleox.servermedic.monitor.JvmReading;
import com.gogleox.servermedic.monitor.Monitor;
import com.gogleox.servermedic.monitor.WorldReading;
import com.gogleox.servermedic.remediation.Operations;
import com.gogleox.servermedic.remediation.Realm;
import com.gogleox.servermedic.storage.DiskQueue;
import com.gogleox.servermedic.storage.ReportFolder;
import com.gogleox.servermedic.storage.SnapshotFile;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** State for one server run. Built when a server starts, dropped when it stops. */
public final class MedicRuntime {
    private static final double NANOS_PER_MS = 1e6;
    /** An hour at the default interval. Keeps looking for findings well below a tick. */
    private static final int ANALYZED_SAMPLES = 720;

    private final String version;
    private final Path serverConfigDir;
    private final Supplier<WorldReading> world;
    private final FailureLog failures = new FailureLog(System::nanoTime);
    private final long startedAt = System.nanoTime();
    private final DiskQueue disk = new DiskQueue();
    private final Incidents incidents;
    private final ReportFolder reports;
    private final Scans scans;
    private final Operations operations;

    private MedicConfig config;
    private boolean configValid;
    private WorkScheduler scheduler;
    private Monitor monitor;
    private boolean reloading;
    private boolean writingReport;
    private boolean stopped;

    private MedicRuntime(String version, Path serverConfigDir, Path dataDir, Supplier<WorldReading> world,
                         Scans scans, Realm realm, ConfigResult loaded) {
        this.version = version;
        this.serverConfigDir = serverConfigDir;
        this.world = world;
        this.scans = scans;
        this.configValid = loaded.config().isPresent();
        this.config = loaded.config().orElseGet(MedicConfig::safeFallback);
        this.scheduler = newScheduler();
        this.monitor = newMonitor();
        this.incidents = new Incidents(dataDir, disk, Instant::now, System::nanoTime, config);
        this.reports = new ReportFolder(dataDir.resolve("reports"));
        this.operations = new Operations(dataDir, disk, realm, this::scheduler, System::nanoTime, this::observed,
                this::reportFailure, config);
    }

    /** @param dataDir the mod's own folder inside the world, created when there is something to save */
    static MedicRuntime start(String version, Path serverConfigDir, Path defaultConfigsDir, Path dataDir,
                              Supplier<WorldReading> world, Scans scans, Realm realm) {
        ConfigResult result = ConfigFile.load(serverConfigDir, defaultConfigsDir);
        logProblems(result);
        if (result.config().isEmpty()) {
            EventLog.warn("config_rejected", "file", ConfigFile.NAME,
                    "using", "safe defaults, commands limited to level 4");
        }
        MedicRuntime runtime = new MedicRuntime(version, serverConfigDir, dataDir, world, scans, realm, result);
        EventLog.info("started", "version", version, "config", runtime.configValid ? "ok" : "rejected");
        return runtime;
    }

    private static void logProblems(ConfigResult result) {
        result.warnings().forEach(warning -> EventLog.warn("config_warning", "detail", warning));
        result.errors().forEach(error -> EventLog.warn("config_error", "detail", error));
    }

    private WorkScheduler newScheduler() {
        MedicConfig.Alerts alerts = config.alerts();
        return new WorkScheduler(
                (long) (config.resources().optionalTickBudgetMs() * NANOS_PER_MS),
                config.resources().maximumQueueEntries(),
                alerts.warningMspt() * NANOS_PER_MS,
                alerts.criticalMspt() * NANOS_PER_MS,
                System::nanoTime,
                failures::record);
    }

    private Monitor newMonitor() {
        MedicConfig.Monitoring monitoring = config.monitoring();
        return new Monitor(
                Duration.ofSeconds(monitoring.sampleIntervalSeconds()),
                Duration.ofMinutes(monitoring.historyMinutes()),
                new JvmProbe(),
                monitoring.dimensionStatistics() ? world : null,
                this::reportFailure);
    }

    /**
     * Reads the config file off the server thread, then swaps the settings in on it. An invalid file
     * changes nothing.
     *
     * @param stillAllowed asked again just before the swap
     * @param done         told the outcome on the server thread
     * @return false if a reload is already running
     */
    public boolean reload(Executor io, Executor serverThread, BooleanSupplier stillAllowed,
                          Consumer<ConfigResult> done) {
        if (reloading) {
            return false;
        }
        reloading = true;
        CompletableFuture.supplyAsync(() -> ConfigFile.reload(serverConfigDir), io)
                .exceptionally(e -> ConfigResult.failed("unexpected error (" + e.getClass().getSimpleName() + ")"))
                .thenAcceptAsync(read -> {
                    reloading = false;
                    if (stopped) {
                        return;
                    }
                    ConfigResult result = stillAllowed.getAsBoolean()
                            ? read
                            : ConfigResult.failed("you no longer have permission");
                    logProblems(result);
                    result.config().ifPresent(this::apply);
                    EventLog.info("config_reload", "result", result.config().isPresent() ? "applied" : "rejected");
                    done.accept(result);
                }, serverThread);
        return true;
    }

    private void apply(MedicConfig next) {
        boolean sameMonitoring = next.monitoring().equals(config.monitoring());
        config = next;
        configValid = true;
        operations.configure(next);
        // Waiting work was planned under the old settings, so it is dropped rather than carried over.
        scheduler.close();
        scheduler = newScheduler();
        if (!sameMonitoring) {
            monitor = newMonitor();
        }
        incidents.configure(config);
    }

    /**
     * Writes a report on the disk thread.
     *
     * @param done told on the server thread: the name if it worked, or else what went wrong
     * @return false if another report is still being written
     */
    public boolean writeReport(String text, String json, Executor serverThread, BiConsumer<String, String> done) {
        if (writingReport) {
            return false;
        }
        int maximum = config.storage().maximumReports();
        int kib = config.storage().maximumReportKib();
        writingReport = true;
        try {
            disk.execute(() -> {
                String name = null;
                String problem = null;
                try {
                    name = reports.write(Instant.now(), text, json, maximum, kib);
                    EventLog.info("report_written", "name", name);
                } catch (IOException | RuntimeException e) {
                    problem = SnapshotFile.describe(e);
                    EventLog.warn("report_failed", "reason", problem);
                }
                String written = name;
                String failed = problem;
                serverThread.execute(() -> {
                    writingReport = false;
                    if (!stopped) {
                        done.accept(written, failed);
                    }
                });
            });
            return true;
        } catch (RejectedExecutionException e) {
            writingReport = false;
            return false;
        }
    }

    /** Looks for what stands out, using only what was already measured. */
    public Analysis.Result analyze(long now, Instant wall) {
        return Analysis.of(new Evidence(now, wall, monitor.sampleInterval(), config.alerts(), monitor.readings(ANALYZED_SAMPLES),
                monitor.jvm().map(JvmReading::heapMax).orElse(OptionalLong.empty()),
                incidents.recent(),
                scans.latestResult().map(scan -> Evidence.Seen.of(scan, wall)).orElse(null)));
    }

    void tickStarted() {
        monitor.tickStarted(System.nanoTime());
    }

    /**
     * Runs after the tick has been timed, so nothing here counts towards the server's tick time.
     *
     * @param display updates what players see and gets the alerts that are due. Timed as part of
     *                Server Medic's own cost
     */
    void tickEnded(Consumer<List<Event>> display) {
        long end = System.nanoTime();
        List<Event> alerts = monitor.tickEnded(end, scheduler.mode() != WorkScheduler.Mode.PAUSED)
                .map(sample -> {
                    incidents.sample(end, sample, monitor.jvm().orElse(null), config);
                    return incidents.takeAlerts(end, config);
                })
                .orElse(List.of());
        operations.update();
        scheduler.update(monitor.loadNanos());
        display.accept(alerts);
        scheduler.run(System.nanoTime() - end);
        monitor.recordOwnTime(System.nanoTime() - end);
    }

    void stop() {
        stopped = true;
        operations.beforeStop();
        scheduler.close();
        incidents.beforeStop();
        if (disk.close()) {
            incidents.finish();
            operations.finish();
        }
        EventLog.info("stopped");
    }

    public String version() {
        return version;
    }

    public MedicConfig config() {
        return config;
    }

    public boolean configValid() {
        return configValid;
    }

    /** Logs an internal error and slows optional work down for a while. */
    public void reportFailure(RuntimeException e) {
        scheduler.reportFailure(e);
    }

    public Monitor monitor() {
        return monitor;
    }

    public Incidents incidents() {
        return incidents;
    }

    public Scans scans() {
        return scans;
    }

    public Operations operations() {
        return operations;
    }

    /** The first file that can't be saved right now. */
    public Optional<String> storageProblem() {
        return incidents.storageProblem().or(() -> Optional.ofNullable(operations.storageProblem()));
    }

    /** What is known about the server right now, in the names used by the audit log. */
    private JsonObject observed() {
        JsonObject observed = new JsonObject();
        monitor.window(System.nanoTime(), Duration.ofMinutes(1)).ifPresent(minute -> {
            observed.addProperty("tps_1m", Math.round(minute.tps() * 100) / 100.0);
            observed.addProperty("tick_ms_1m", Math.round(minute.meanNanos() / 1e4) / 100.0);
        });
        monitor.world().ifPresent(counted -> {
            counted.entities().ifPresent(total -> observed.addProperty("entities", total));
            observed.addProperty("counted_seconds_ago", monitor.worldAge(System.nanoTime()).toSeconds());
        });
        incidents.open().stream().findFirst()
                .ifPresent(incident -> observed.addProperty("open_incident", incident.id()));
        return observed;
    }

    public WorkScheduler scheduler() {
        return scheduler;
    }

    public FailureLog failures() {
        return failures;
    }

    public Duration uptime() {
        return Duration.ofNanos(System.nanoTime() - startedAt);
    }
}
