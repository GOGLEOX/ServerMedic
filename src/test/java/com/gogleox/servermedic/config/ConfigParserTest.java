package com.gogleox.servermedic.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfigParserTest {

    @Test
    void emptyConfigUsesDefaultsWithAutomationOff() {
        ConfigResult result = ConfigParser.parse(Map.of());

        MedicConfig config = result.config().orElseThrow();
        assertEquals(List.of(), result.warnings());
        assertEquals(5, config.monitoring().sampleIntervalSeconds());
        assertEquals(2, config.permissions().view());
        assertFalse(config.remediation().automation().enabled());
        assertTrue(config.remediation().policies().isEmpty());
    }

    @ParameterizedTest
    @CsvSource({
            "monitoring.sample_interval_seconds, 0",
            "monitoring.sample_interval_seconds, 61",
            "monitoring.sample_interval_seconds, 4294967301",
            "monitoring.sample_interval_seconds, 2.5",
            "monitoring.sample_interval_seconds, text",
            "monitoring.dimension_statistics, 1",
            "alerts.warning_tps, 20.1",
            "alerts.warning_tps, NaN",
            "alerts.warning_mspt, Infinity",
            "alerts.critical_tps, 18",
            "alerts.critical_mspt, 50",
            "alerts.warning_heap_percent, 101",
            "resources.optional_tick_budget_ms, 2.1",
            "resources.maximum_concurrent_jobs, 2",
            "remediation.maximum_entities_per_tick, 0",
            "remediation.maximum_entities_per_operation, 99",
            "remediation.maximum_entities_per_hour, 999",
            "permissions.view_level, 5",
    })
    void invalidValueRejectsTheWholeConfigAndNamesTheKey(String path, String value) {
        ConfigResult result = ConfigParser.parse(at(path, literal(value)));

        assertTrue(result.config().isEmpty());
        String section = path.substring(0, path.indexOf('.'));
        assertTrue(result.errors().stream().allMatch(e -> e.startsWith(section + ".")), result.errors()::toString);
    }

    @ParameterizedTest
    @CsvSource({
            "remediation.require_confirmation, false",
            "remediation.audit_logging, false",
            "remediation.protection.protect_tamed, false",
            "remediation.protection.protect_unknown_modded, false",
            "permissions.remediate_level, 2",
            "permissions.configure_level, 3",
            "permissions.override_protection_level, 3",
    })
    void safeguardsCannotBeLowered(String path, String value) {
        ConfigResult result = ConfigParser.parse(at(path, literal(value)));

        assertTrue(result.config().isEmpty());
        assertEquals(1, result.errors().size());
        assertTrue(result.errors().get(0).startsWith(path + ":"));
    }

    @Test
    void everyProblemIsReportedAtOnce() {
        ConfigResult result = ConfigParser.parse(Map.of(
                "monitoring", Map.of("history_minutes", 1),
                "storage", Map.of("maximum_reports", 0)));

        assertEquals(2, result.errors().size());
    }

    @Test
    void unknownKeysWarnExceptWhereTheyWouldHideAMissingSafeguard() {
        ConfigResult harmless = ConfigParser.parse(at("monitoring.colour", "red"));
        assertTrue(harmless.config().isPresent());
        assertEquals(1, harmless.warnings().size());

        assertTrue(ConfigParser.parse(at("remediation.protection.protect_nmaed", true)).config().isEmpty());
        assertTrue(ConfigParser.parse(at("permissions.veiw_level", 4)).config().isEmpty());
    }

    @Test
    void wrongTypeForATableIsAnError() {
        assertTrue(ConfigParser.parse(Map.of("alerts", true)).config().isEmpty());
    }

    @Test
    void historyThatDoesNotFitTheMemoryTargetIsRejected() {
        Map<String, Object> monitoring = Map.of("sample_interval_seconds", 1, "history_minutes", 120);
        assertTrue(ConfigParser.parse(Map.of("monitoring", monitoring)).config().isPresent());
        assertTrue(ConfigParser.parse(Map.of("monitoring", monitoring,
                "resources", Map.of("tracked_memory_target_mb", 1))).config().isEmpty());
    }

    @Test
    void protectionListsAreValidatedAndCapped() {
        String path = "remediation.protection.protected_entity_types";
        assertTrue(ConfigParser.parse(at(path, List.of("minecraft:allay"))).config().isPresent());
        assertTrue(ConfigParser.parse(at(path, List.of("Not An Id"))).config().isEmpty());
        assertTrue(ConfigParser.parse(at(path, List.of(7))).config().isEmpty());

        List<String> tooMany = IntStream.range(0, 257).mapToObj(i -> "mod:e" + i).toList();
        assertTrue(ConfigParser.parse(at(path, tooMany)).config().isEmpty());
    }

    @Test
    void askingForAutomationWarnsAndStaysOff() {
        Map<String, Object> policy = Map.of("enabled", true, "allowed_entity_types", List.of("minecraft:item"));
        ConfigResult result = ConfigParser.parse(Map.of("remediation", Map.of(
                "automation", Map.of("enabled", true),
                "policies", Map.of("sweep", policy))));

        MedicConfig.Remediation remediation = result.config().orElseThrow().remediation();
        assertFalse(remediation.automation().enabled());
        assertFalse(remediation.policies().get("sweep").enabled());
        assertEquals(2, result.warnings().size());
    }

    @ParameterizedTest
    @CsvSource({
            "items, minecraft:item, true",
            "items, minecraft:villager, false",
            "xp, minecraft:experience_orb, true",
            "projectiles, minecraft:arrow, true",
            "projectiles, minecraft:trident, false",
            "mobs, minecraft:zombie, false",
    })
    void policiesOnlyAcceptKnownSafeTargets(String category, String type, boolean accepted) {
        ConfigResult result = ConfigParser.parse(at("remediation.policies.p",
                Map.of("category", category, "allowed_entity_types", List.of(type))));

        assertEquals(accepted, result.config().isPresent(), result.errors()::toString);
    }

    @Test
    void policyCountAndNamesAreLimited() {
        Map<String, Object> many = IntStream.range(0, 17).boxed().collect(Collectors.toMap(i -> "p" + i, i -> Map.of()));
        assertTrue(ConfigParser.parse(at("remediation.policies", many)).config().isEmpty());
        assertTrue(ConfigParser.parse(at("remediation.policies.Bad-Name", Map.of())).config().isEmpty());
    }

    @Test
    void safeFallbackTurnsRemediationOffAndLimitsCommandsToOwners() {
        MedicConfig fallback = MedicConfig.safeFallback();

        assertFalse(fallback.remediation().enabled());
        assertEquals(MedicConfig.Permissions.ownersOnly(), fallback.permissions());
    }

    private static Map<String, Object> at(String path, Object value) {
        int dot = path.lastIndexOf('.');
        Map<String, Object> map = new HashMap<>(Map.of(path.substring(dot + 1), value));
        return dot < 0 ? map : at(path.substring(0, dot), map);
    }

    /** Gives CSV text the type the TOML parser would. */
    private static Object literal(String text) {
        if (text.equals("true") || text.equals("false")) {
            return Boolean.valueOf(text);
        }
        try {
            return Long.valueOf(text);
        } catch (NumberFormatException notWhole) {
            try {
                return Double.valueOf(text);
            } catch (NumberFormatException notNumber) {
                return text;
            }
        }
    }
}
