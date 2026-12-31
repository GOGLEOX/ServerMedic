package com.gogleox.servermedic.config;

import com.gogleox.servermedic.monitor.Monitor;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Turns raw TOML values into a {@link MedicConfig}. Missing keys use defaults. Any invalid value
 * rejects the whole file, so a server never runs on a half-applied config.
 */
public final class ConfigParser {
    private static final int MAX_POLICIES = 16;

    private static final Pattern NAMESPACE = Pattern.compile("[a-z0-9_.-]{1,64}");
    private static final Pattern ID = Pattern.compile("[a-z0-9_.-]{1,64}:[a-z0-9_./-]{1,192}");
    private static final Pattern ZONE = Pattern.compile(ID.pattern() + "( -?[0-9]{1,8}){4}");
    private static final Pattern POLICY_NAME = Pattern.compile("[a-z0-9_]{1,32}");
    private static final Pattern MODE = Pattern.compile("threshold");
    private static final Pattern CATEGORY = Pattern.compile("items|xp|projectiles");
    private static final String ID_HINT = "an ID like \"minecraft:item\"";

    private final List<String> errors = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();

    private ConfigParser() {
    }

    public static ConfigResult parse(Map<String, Object> toml) {
        ConfigParser parser = new ConfigParser();
        MedicConfig config = parser.read(new ConfigSection("", toml, parser.errors));
        return new ConfigResult(config, parser.errors, parser.warnings);
    }

    private MedicConfig read(ConfigSection root) {
        MedicConfig.Monitoring monitoring = monitoring(root.section("monitoring"));
        MedicConfig config = new MedicConfig(
                monitoring,
                alerts(root.section("alerts"), monitoring),
                incidents(root.section("incidents")),
                diagnostics(root.section("diagnostics")),
                resources(root.section("resources"), monitoring),
                remediation(root.section("remediation")),
                storage(root.section("storage")),
                permissions(root.section("permissions")));
        warnUnknown(root);
        return config;
    }

    private MedicConfig.Monitoring monitoring(ConfigSection s) {
        var monitoring = new MedicConfig.Monitoring(
                s.integer("sample_interval_seconds", 5, 1, 60),
                s.integer("history_minutes", 60, 5, 120),
                s.bool("dimension_statistics", true),
                s.integer("live_interval_seconds", 2, 1, 60));
        warnUnknown(s);
        return monitoring;
    }

    private MedicConfig.Alerts alerts(ConfigSection s, MedicConfig.Monitoring monitoring) {
        var alerts = new MedicConfig.Alerts(
                s.bool("enabled", true),
                s.bool("offline_summaries", true),
                s.decimal("warning_tps", 18, 0, 20),
                s.decimal("critical_tps", 15, 0, 20),
                s.decimal("warning_mspt", 50, 1, 60_000),
                s.decimal("critical_mspt", 75, 1, 60_000),
                s.integer("warning_heap_percent", 85, 1, 100),
                s.integer("sustained_duration_seconds", 30, 5, 3600),
                s.integer("recovery_duration_seconds", 60, 5, 3600),
                s.integer("cooldown_seconds", 120, 10, 86_400));
        if (alerts.criticalTps() >= alerts.warningTps()) {
            s.error("critical_tps", "must be lower than warning_tps");
        }
        if (alerts.criticalMspt() <= alerts.warningMspt()) {
            s.error("critical_mspt", "must be higher than warning_mspt");
        }
        if (alerts.sustainedDurationSeconds() < monitoring.sampleIntervalSeconds()) {
            s.error("sustained_duration_seconds", "must be at least monitoring.sample_interval_seconds");
        }
        warnUnknown(s);
        return alerts;
    }

    private MedicConfig.Incidents incidents(ConfigSection s) {
        var incidents = new MedicConfig.Incidents(
                s.bool("enabled", true),
                s.integer("retention_days", 30, 1, 365),
                s.integer("maximum_records", 1000, 1, 10_000));
        warnUnknown(s);
        return incidents;
    }

    private MedicConfig.Diagnostics diagnostics(ConfigSection s) {
        var diagnostics = new MedicConfig.Diagnostics(
                s.bool("enabled", true),
                s.integer("maximum_duration_seconds", 30, 5, 120),
                s.bool("allow_teleport", true),
                s.integer("top_results", 20, 1, 50),
                s.integer("maximum_candidates", 5000, 1, 10_000));
        warnUnknown(s);
        return diagnostics;
    }

    private MedicConfig.Resources resources(ConfigSection s, MedicConfig.Monitoring monitoring) {
        var resources = new MedicConfig.Resources(
                s.decimal("optional_tick_budget_ms", 1.0, 0.1, 2.0),
                s.decimal("routine_target_mspt_overhead", 0.1, 0.01, 1.0),
                s.integer("maximum_concurrent_jobs", 1, 1, 1),
                s.integer("maximum_queue_entries", 128, 1, 1024),
                s.integer("tracked_memory_target_mb", 10, 1, 64));
        long needed = Monitor.estimateBytes(
                Duration.ofSeconds(monitoring.sampleIntervalSeconds()),
                Duration.ofMinutes(monitoring.historyMinutes()));
        if (needed > resources.trackedMemoryTargetMb() * 1024L * 1024L) {
            s.error("tracked_memory_target_mb", "is too low for the history kept. Raise it, shorten "
                    + "monitoring.history_minutes or raise monitoring.sample_interval_seconds");
        }
        warnUnknown(s);
        return resources;
    }

    private MedicConfig.Remediation remediation(ConfigSection s) {
        s.alwaysTrue("require_confirmation");
        s.alwaysTrue("audit_logging");
        int perTick = s.integer("maximum_entities_per_tick", 100, 1, 200);
        int perOperation = s.integer("maximum_entities_per_operation", 1000, 1, 5000);
        int perHour = s.integer("maximum_entities_per_hour", 2000, 1, 10_000);
        if (perTick > perOperation) {
            s.error("maximum_entities_per_tick", "must not exceed maximum_entities_per_operation");
        }
        if (perOperation > perHour) {
            s.error("maximum_entities_per_operation", "must not exceed maximum_entities_per_hour");
        }
        var remediation = new MedicConfig.Remediation(
                s.bool("enabled", true),
                s.integer("confirmation_timeout_seconds", 30, 5, 120),
                perTick,
                perOperation,
                perHour,
                s.bool("broadcast_cleanup", true),
                protection(s.section("protection")),
                automation(s.section("automation")),
                policies(s.section("policies"), perOperation));
        rejectUnknown(s);
        return remediation;
    }

    private MedicConfig.Protection protection(ConfigSection s) {
        s.alwaysTrue("protect_tamed");
        s.alwaysTrue("protect_unknown_modded");
        var protection = new MedicConfig.Protection(
                s.bool("protect_named", true),
                s.bool("protect_villagers", true),
                s.bool("protect_persistent", true),
                s.integer("minimum_item_age_seconds", 120, 0, 3600),
                s.textList("protected_namespaces", NAMESPACE, "a namespace like \"minecraft\""),
                s.textList("protected_entity_types", ID, ID_HINT),
                s.textList("protected_item_ids", ID, ID_HINT),
                s.textList("protected_tags", ID, ID_HINT),
                s.textList("protected_zones", ZONE, "a dimension and two corners like "
                        + "\"minecraft:overworld -100 -100 100 100\"").stream().map(Zone::parse).toList(),
                s.integer("minimum_player_distance_blocks", 32, 0, 256));
        rejectUnknown(s);
        return protection;
    }

    private MedicConfig.Automation automation(ConfigSection s) {
        var automation = new MedicConfig.Automation(
                enabledIfAvailable(s),
                s.integer("warning_seconds", 30, 5, 600),
                s.integer("cooldown_seconds", 120, 30, 86_400),
                s.integer("verification_seconds", 30, 10, 600),
                s.integer("max_ineffective_attempts", 3, 1, 10));
        rejectUnknown(s);
        return automation;
    }

    private Map<String, MedicConfig.Policy> policies(ConfigSection s, int perOperation) {
        if (s.keys().size() > MAX_POLICIES) {
            s.error("*", "at most " + MAX_POLICIES + " policies are allowed");
            return Map.of();
        }
        Map<String, MedicConfig.Policy> policies = new LinkedHashMap<>();
        for (String name : s.keys()) {
            if (POLICY_NAME.matcher(name).matches()) {
                policies.put(name, policy(s.section(name), perOperation));
            } else {
                s.error(name, "policy names use a-z, 0-9 and _ only, up to 32 characters");
            }
        }
        return Collections.unmodifiableMap(policies);
    }

    private MedicConfig.Policy policy(ConfigSection s, int perOperation) {
        var policy = new MedicConfig.Policy(
                enabledIfAvailable(s),
                s.text("mode", "threshold", MODE, "\"threshold\""),
                s.text("category", "items", CATEGORY, "\"items\", \"xp\" or \"projectiles\""),
                s.textList("allowed_entity_types", ID, ID_HINT),
                s.text("dimension", "minecraft:overworld", ID, "a dimension like \"minecraft:overworld\""),
                s.integer("minimum_eligible_entities", 2000, 1, 100_000),
                s.integer("sustained_seconds", 60, 5, 3600),
                s.integer("max_removals", Math.min(500, perOperation), 1, perOperation));
        checkAllowedTypes(s, policy);
        rejectUnknown(s);
        return policy;
    }

    private void checkAllowedTypes(ConfigSection s, MedicConfig.Policy policy) {
        List<String> types = policy.allowedEntityTypes();
        boolean allowed = switch (policy.category()) {
            case "items" -> types.equals(List.of("minecraft:item"));
            case "xp" -> types.equals(List.of("minecraft:experience_orb"));
            default -> !types.isEmpty() && !types.contains("minecraft:trident");
        };
        if (!allowed) {
            s.error("allowed_entity_types", switch (policy.category()) {
                case "items" -> "must be [\"minecraft:item\"] for the items category";
                case "xp" -> "must be [\"minecraft:experience_orb\"] for the xp category";
                default -> "must name at least one projectile and cannot include minecraft:trident";
            });
        }
    }

    /** Automatic cleanup isn't supported, so asking for it gets a warning. */
    private boolean enabledIfAvailable(ConfigSection s) {
        if (s.bool("enabled", false)) {
            warnings.add(s.pathOf("enabled") + ": automatic cleanup is not in this build, so this stays off");
        }
        return false;
    }

    private MedicConfig.Storage storage(ConfigSection s) {
        var storage = new MedicConfig.Storage(
                s.integer("audit_retention_days", 30, 1, 365),
                s.integer("audit_maximum_records", 10_000, 100, 100_000),
                s.integer("maximum_reports", 50, 1, 500),
                s.integer("maximum_report_kib", 256, 16, 4096));
        warnUnknown(s);
        return storage;
    }

    private MedicConfig.Permissions permissions(ConfigSection s) {
        var permissions = new MedicConfig.Permissions(
                s.integer("view_level", 2, 0, 4),
                s.integer("alert_level", 2, 0, 4),
                s.integer("diagnose_level", 3, 0, 4),
                s.integer("teleport_level", 3, 0, 4),
                s.integer("report_level", 3, 0, 4),
                s.integer("remediate_level", 3, 3, 4),
                s.integer("audit_level", 3, 0, 4),
                s.integer("configure_level", 4, 4, 4),
                s.integer("override_protection_level", 4, 4, 4),
                s.bool("luckperms_enabled", true));
        rejectUnknown(s);
        return permissions;
    }

    private void warnUnknown(ConfigSection s) {
        s.unknownKeys().forEach(key -> warnings.add(key + ": not a Server Medic setting, ignored"));
    }

    /** A misspelled protection or permission would leave the owner thinking it applies. */
    private void rejectUnknown(ConfigSection s) {
        s.unknownKeys().forEach(key -> errors.add(key + ": not a Server Medic setting"));
    }
}
