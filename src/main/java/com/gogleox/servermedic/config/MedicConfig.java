package com.gogleox.servermedic.config;

import java.util.List;
import java.util.Map;

/** A validated, immutable configuration. Only {@link ConfigParser} should create one. */
public record MedicConfig(
        Monitoring monitoring,
        Alerts alerts,
        Incidents incidents,
        Diagnostics diagnostics,
        Resources resources,
        Remediation remediation,
        Storage storage,
        Permissions permissions) {

    public record Monitoring(
            int sampleIntervalSeconds,
            int historyMinutes,
            boolean dimensionStatistics,
            int liveIntervalSeconds) {
    }

    public record Alerts(
            boolean enabled,
            boolean offlineSummaries,
            double warningTps,
            double criticalTps,
            double warningMspt,
            double criticalMspt,
            int warningHeapPercent,
            int sustainedDurationSeconds,
            int recoveryDurationSeconds,
            int cooldownSeconds) {
    }

    public record Incidents(boolean enabled, int retentionDays, int maximumRecords) {
    }

    public record Diagnostics(
            boolean enabled,
            int maximumDurationSeconds,
            boolean allowTeleport,
            int topResults,
            int maximumCandidates) {
    }

    public record Resources(
            double optionalTickBudgetMs,
            double routineTargetMsptOverhead,
            int maximumConcurrentJobs,
            int maximumQueueEntries,
            int trackedMemoryTargetMb) {
    }

    /** Confirmation and audit logging have no field here because they cannot be switched off. */
    public record Remediation(
            boolean enabled,
            int confirmationTimeoutSeconds,
            int maximumEntitiesPerTick,
            int maximumEntitiesPerOperation,
            int maximumEntitiesPerHour,
            boolean broadcastCleanup,
            Protection protection,
            Automation automation,
            Map<String, Policy> policies) {
    }

    /** Tamed and unknown modded entities are always protected, so they have no field here. */
    public record Protection(
            boolean protectNamed,
            boolean protectVillagers,
            boolean protectPersistent,
            int minimumItemAgeSeconds,
            List<String> protectedNamespaces,
            List<String> protectedEntityTypes,
            List<String> protectedItemIds,
            List<String> protectedTags,
            List<Zone> protectedZones,
            int minimumPlayerDistanceBlocks) {
    }

    public record Automation(
            boolean enabled,
            int warningSeconds,
            int cooldownSeconds,
            int verificationSeconds,
            int maxIneffectiveAttempts) {
    }

    public record Policy(
            boolean enabled,
            String mode,
            String category,
            List<String> allowedEntityTypes,
            String dimension,
            int minimumEligibleEntities,
            int sustainedSeconds,
            int maxRemovals) {
    }

    public record Storage(
            int auditRetentionDays,
            int auditMaximumRecords,
            int maximumReports,
            int maximumReportKib) {
    }

    public record Permissions(
            int view,
            int alert,
            int diagnose,
            int teleport,
            int report,
            int remediate,
            int audit,
            int configure,
            int overrideProtection,
            boolean luckPermsEnabled) {

        /** Used when the owner's own levels could not be read, so nothing opens up by accident. */
        static Permissions ownersOnly() {
            return new Permissions(4, 4, 4, 4, 4, 4, 4, 4, 4, false);
        }
    }

    /**
     * What the mod runs on when the config file is unusable: default monitoring values, remediation
     * off, and every command limited to level 4.
     */
    public static MedicConfig safeFallback() {
        MedicConfig d = ConfigParser.parse(Map.of()).config().orElseThrow();
        Remediation r = d.remediation;
        Remediation off = new Remediation(false, r.confirmationTimeoutSeconds, r.maximumEntitiesPerTick,
                r.maximumEntitiesPerOperation, r.maximumEntitiesPerHour, r.broadcastCleanup,
                r.protection, r.automation, Map.of());
        return new MedicConfig(d.monitoring, d.alerts, d.incidents, d.diagnostics, d.resources, off,
                d.storage, Permissions.ownersOnly());
    }
}
