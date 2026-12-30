package com.gogleox.servermedic.command;

import com.gogleox.servermedic.MedicRuntime;
import com.gogleox.servermedic.config.MedicConfig;
import com.gogleox.servermedic.diagnostic.Scan;
import com.gogleox.servermedic.diagnostic.Spot;
import com.gogleox.servermedic.diagnostic.Tally;
import com.gogleox.servermedic.incident.Incident;
import com.gogleox.servermedic.intelligence.Analysis;
import com.gogleox.servermedic.intelligence.Finding;
import com.gogleox.servermedic.monitor.JvmReading;
import com.gogleox.servermedic.monitor.WindowStats;
import com.gogleox.servermedic.monitor.WorldReading;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * Builds reports that are safe to share: no player names or IDs, addresses or file paths, and coordinates
 * only when asked for.
 *
 * @param text for people
 * @param json for tools
 */
record Export(String text, String json) {
    static final int MAX_INCIDENTS = 100;
    private static final String HINTS = "These are hints, not proof of a cause.";

    /**
     * @param listed   the newest incidents, at most {@link #MAX_INCIDENTS}
     * @param platform the Minecraft, Forge and Java versions
     */
    static Export health(MedicRuntime runtime, List<Incident> listed, String platform, long now, Instant wall) {
        MedicConfig config = runtime.config();
        int kept = runtime.incidents().ids().size();

        StringBuilder text = header("Server Medic report", runtime, platform, wall);
        section(text, "Now", Report.health(runtime.monitor(), now, config,
                Runtime.getRuntime().availableProcessors()));
        section(text, "Last 60 minutes", Report.history(runtime.monitor(), now, 60, config));
        runtime.monitor().world().ifPresent(world -> section(text, "Dimensions", Report.dimensions(world)));
        Analysis.Result analysis = runtime.analyze(now, wall);
        text.append("\nWhat stands out\n  ").append(analysis.basis()).append("\n  ").append(HINTS).append('\n');
        for (Finding finding : analysis.findings()) {
            section(text, finding.summary(), FindingCommands.lines(finding));
        }
        section(text, "Server Medic itself", Report.overhead(runtime.monitor(), runtime.scheduler(),
                runtime.failures(), now, config.resources(), runtime.incidents().storageProblem()));
        section(text, "Incidents, " + listed.size() + " of " + kept + " kept",
                listed.stream().map(i -> IncidentText.row(i, wall)).toList());

        JsonObject json = root("health", runtime, platform, wall);
        JsonArray windows = new JsonArray();
        for (int minutes : new int[] {1, 5, 15, 60}) {
            runtime.monitor().window(now, Duration.ofMinutes(minutes))
                    .ifPresent(stats -> windows.add(window(minutes, stats)));
        }
        json.add("windows", windows);
        runtime.monitor().jvm().ifPresent(jvm -> json.add("memory", memory(jvm)));
        runtime.monitor().world().ifPresent(world -> json.add("dimensions", dimensions(world)));
        json.add("findings", findings(analysis));
        JsonArray incidents = new JsonArray();
        listed.forEach(incident -> incidents.add(incident.toJson()));
        json.add("incidents", incidents);
        json.addProperty("incidents_kept", kept);
        return finish(text, json);
    }

    static Export incident(MedicRuntime runtime, Incident incident, String platform, Instant wall) {
        StringBuilder text = header("Server Medic incident " + incident.id(), runtime, platform, wall);
        section(text, IncidentText.title(incident), IncidentText.details(incident));
        JsonObject json = root("incident", runtime, platform, wall);
        json.add("incident", incident.toJson());
        return finish(text, json);
    }

    /** @param coordinates whether to say where the fullest chunks are */
    static Export scan(MedicRuntime runtime, Scan scan, boolean coordinates, String platform, Instant wall) {
        Tally sum = scan.sum();
        String scope = scan.scope().chunk() && !coordinates
                ? "one chunk in " + scan.scope().dimension() : ScanText.scope(scan);
        StringBuilder text = header("Server Medic scan " + scan.id(), runtime, platform, wall);
        List<Report.Line> lines = new ArrayList<>(List.of(Report.Line.of("Scope", scope)));
        lines.addAll(ScanText.summary(scan));
        section(text, "Result", lines);
        text.append("\n").append(ScanText.CAVEAT).append("\n");
        section(text, "Entity types", ScanText.counts(sum.entities()));
        section(text, "Block entity types", ScanText.counts(sum.blockEntities()));
        section(text, "By mod", ScanText.counts(sum.namespaces()));
        section(text, "Chunks with the most entities", spots(scan.entitySpots(), coordinates));
        section(text, "Chunks with the most block entities", spots(scan.blockSpots(), coordinates));

        JsonObject json = root("scan", runtime, platform, wall);
        json.addProperty("scan", scan.id());
        json.addProperty("scope", scope);
        json.addProperty("started_utc", scan.startedWall().toString());
        json.addProperty("state", scan.state().name());
        json.addProperty("reason", scan.reason());
        json.addProperty("took_ms", scan.taken().toMillis());
        json.addProperty("chunks_loaded", scan.total());
        json.addProperty("chunks_read", scan.read());
        json.addProperty("chunks_unloaded", scan.unloaded());
        JsonObject dimensions = new JsonObject();
        scan.dimensions().forEach((name, tally) -> {
            JsonObject part = new JsonObject();
            part.addProperty("chunks", tally.chunks());
            part.addProperty("active_chunks", tally.tickingChunks());
            part.addProperty("entities_in_active_chunks", tally.tickingEntities());
            part.add("entities", counts(tally.entities()));
            part.add("block_entities", counts(tally.blockEntities()));
            dimensions.add(name, part);
        });
        json.add("dimensions", dimensions);
        json.add("most_entities", spotsJson(scan.entitySpots(), coordinates));
        json.add("most_block_entities", spotsJson(scan.blockSpots(), coordinates));
        return finish(text, json);
    }

    private static List<Report.Line> spots(List<Spot> spots, boolean coordinates) {
        return spots.stream().map(spot -> {
            Report.Line line = ScanText.spot(spot);
            return coordinates ? line : Report.Line.of("A chunk in " + spot.dimension(), line.value());
        }).toList();
    }

    private static JsonObject counts(List<Tally.Count> counts) {
        JsonObject json = new JsonObject();
        counts.forEach(count -> json.addProperty(count.name(), count.count()));
        return json;
    }

    private static JsonArray spotsJson(List<Spot> spots, boolean coordinates) {
        JsonArray all = new JsonArray();
        for (Spot spot : spots) {
            JsonObject json = new JsonObject();
            json.addProperty("dimension", spot.dimension());
            if (coordinates) {
                json.addProperty("chunk_x", spot.x());
                json.addProperty("chunk_z", spot.z());
            }
            json.addProperty("active", spot.ticking());
            json.addProperty("count", spot.count());
            json.addProperty("mostly", spot.mostly());
            json.addProperty("of_that", spot.ofThat());
            all.add(json);
        }
        return all;
    }

    private static StringBuilder header(String title, MedicRuntime runtime, String platform, Instant wall) {
        MedicConfig.Alerts limits = runtime.config().alerts();
        StringBuilder text = new StringBuilder(title).append('\n');
        section(text, "", List.of(
                Report.Line.of("Created", wall.truncatedTo(ChronoUnit.SECONDS).toString()),
                Report.Line.of("Versions", "Server Medic " + runtime.version() + ", " + platform),
                Report.Line.of("Uptime", Report.duration(runtime.uptime())),
                Report.Line.of("Warning limits", limits.warningTps() + " TPS, " + limits.warningMspt()
                        + " ms, heap " + limits.warningHeapPercent() + "%"),
                Report.Line.of("Critical limits", limits.criticalTps() + " TPS, " + limits.criticalMspt() + " ms")));
        return text;
    }

    private static void section(StringBuilder text, String title, List<Report.Line> lines) {
        text.append('\n');
        if (!title.isEmpty()) {
            text.append(title).append('\n');
        }
        lines.forEach(line -> text.append("  ").append(line.label()).append(": ").append(line.value()).append('\n'));
    }

    private static JsonObject root(String type, MedicRuntime runtime, String platform, Instant wall) {
        MedicConfig.Alerts limits = runtime.config().alerts();
        JsonObject json = new JsonObject();
        json.addProperty("schema", 1);
        json.addProperty("type", type);
        json.addProperty("created_utc", wall.toString());
        json.addProperty("server_medic", runtime.version());
        json.addProperty("platform", platform);
        json.addProperty("uptime_seconds", runtime.uptime().toSeconds());
        JsonObject limit = new JsonObject();
        limit.addProperty("warning_tps", limits.warningTps());
        limit.addProperty("critical_tps", limits.criticalTps());
        limit.addProperty("warning_tick_ms", limits.warningMspt());
        limit.addProperty("critical_tick_ms", limits.criticalMspt());
        limit.addProperty("warning_heap_percent", limits.warningHeapPercent());
        json.add("limits", limit);
        return json;
    }

    private static JsonObject findings(Analysis.Result analysis) {
        JsonObject json = new JsonObject();
        json.addProperty("basis", analysis.basis());
        json.addProperty("note", HINTS);
        JsonArray all = new JsonArray();
        for (Finding finding : analysis.findings()) {
            JsonObject part = new JsonObject();
            part.addProperty("kind", finding.kind().word());
            part.addProperty("severity", finding.severity().name());
            part.addProperty("confidence", finding.confidence().name());
            part.addProperty("summary", finding.summary());
            part.addProperty("measured", finding.measured());
            part.addProperty("meaning", finding.meaning());
            part.addProperty("advice", finding.advice());
            part.addProperty("limits", finding.limits());
            all.add(part);
        }
        json.add("list", all);
        return json;
    }

    private static JsonObject window(int minutes, WindowStats stats) {
        JsonObject json = new JsonObject();
        json.addProperty("minutes", minutes);
        json.addProperty("measured_seconds", stats.coveredNanos() / 1_000_000_000L);
        json.addProperty("ticks", stats.ticks());
        json.addProperty("tps", stats.tps());
        json.addProperty("tick_ms_mean", stats.meanNanos() / 1e6);
        json.addProperty("tick_ms_p95", stats.p95Nanos() / 1e6);
        json.addProperty("tick_ms_p99", stats.p99Nanos() / 1e6);
        json.addProperty("tick_ms_peak", stats.peakNanos() / 1e6);
        json.addProperty("own_ms_mean", stats.ownMeanNanos() / 1e6);
        stats.cpu().ifPresent(cpu -> json.addProperty("cpu_share", cpu));
        json.addProperty("heap_peak_bytes", stats.peakHeap());
        stats.gcRuns().ifPresent(runs -> json.addProperty("gc_runs", runs));
        stats.gcMillis().ifPresent(millis -> json.addProperty("gc_ms", millis));
        return json;
    }

    private static JsonObject memory(JvmReading jvm) {
        JsonObject json = new JsonObject();
        json.addProperty("heap_used_bytes", jvm.heapUsed());
        json.addProperty("heap_committed_bytes", jvm.heapCommitted());
        jvm.heapMax().ifPresent(max -> json.addProperty("heap_max_bytes", max));
        json.addProperty("outside_heap_bytes", jvm.nonHeapUsed());
        return json;
    }

    private static JsonArray dimensions(WorldReading world) {
        JsonArray all = new JsonArray();
        world.dimensions().forEach(dimension -> {
            JsonObject json = new JsonObject();
            json.addProperty("id", dimension.id());
            json.addProperty("chunks", dimension.chunks());
            dimension.entities().ifPresent(count -> json.addProperty("entities", count));
            json.addProperty("force_loaded", dimension.forcedChunks());
            all.add(json);
        });
        return all;
    }

    private static Export finish(StringBuilder text, JsonObject json) {
        return new Export(text.toString(), new GsonBuilder().setPrettyPrinting().create().toJson(json) + "\n");
    }
}
