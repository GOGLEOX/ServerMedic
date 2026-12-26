package com.gogleox.servermedic.config;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Reads one TOML table, recording every problem instead of stopping at the first. */
final class ConfigSection {
    private static final int MAX_LIST_ENTRIES = 256;

    private final String path;
    private final Map<String, Object> values;
    private final List<String> errors;
    private final Set<String> known = new HashSet<>();

    ConfigSection(String path, Map<String, Object> values, List<String> errors) {
        this.path = path;
        this.values = values;
        this.errors = errors;
    }

    String pathOf(String key) {
        return path.isEmpty() ? key : path + "." + key;
    }

    void error(String key, String message) {
        errors.add(pathOf(key) + ": " + message);
    }

    @SuppressWarnings("unchecked")
    ConfigSection section(String key) {
        Object value = take(key);
        if (value != null && !(value instanceof Map)) {
            error(key, "must be a table");
        }
        Map<String, Object> table = value instanceof Map ? (Map<String, Object>) value : Map.of();
        return new ConfigSection(pathOf(key), table, errors);
    }

    boolean bool(String key, boolean fallback) {
        Object value = take(key);
        if (value == null) {
            return fallback;
        }
        if (value instanceof Boolean b) {
            return b;
        }
        error(key, "must be true or false");
        return fallback;
    }

    /** For safeguards that appear in the file so owners can see them, but cannot be turned off. */
    void alwaysTrue(String key) {
        if (!bool(key, true)) {
            error(key, "cannot be turned off");
        }
    }

    int integer(String key, int fallback, int min, int max) {
        Object value = take(key);
        if (value == null) {
            return fallback;
        }
        if (value instanceof Integer || value instanceof Long) {
            long number = ((Number) value).longValue();
            if (number >= min && number <= max) {
                return (int) number;
            }
        }
        error(key, min == max
                ? "must be " + min
                : "must be a whole number from " + min + " to " + max);
        return fallback;
    }

    double decimal(String key, double fallback, double min, double max) {
        Object value = take(key);
        if (value == null) {
            return fallback;
        }
        // The comparison is false for NaN, so NaN is rejected here too.
        if (value instanceof Number number && number.doubleValue() >= min && number.doubleValue() <= max) {
            return number.doubleValue();
        }
        error(key, "must be a number from " + min + " to " + max);
        return fallback;
    }

    String text(String key, String fallback, Pattern allowed, String expected) {
        Object value = take(key);
        if (value == null) {
            return fallback;
        }
        if (value instanceof String s && allowed.matcher(s).matches()) {
            return s;
        }
        error(key, "must be " + expected);
        return fallback;
    }

    List<String> textList(String key, Pattern allowed, String expected) {
        Object value = take(key);
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> list) || list.size() > MAX_LIST_ENTRIES) {
            error(key, "must be a list of at most " + MAX_LIST_ENTRIES + " entries");
            return List.of();
        }
        for (Object entry : list) {
            if (!(entry instanceof String s) || !allowed.matcher(s).matches()) {
                error(key, "every entry must be " + expected);
                return List.of();
            }
        }
        return list.stream().map(String.class::cast).distinct().toList();
    }

    Set<String> keys() {
        return values.keySet();
    }

    /** Keys in the file that nothing asked for. Call after reading everything else. */
    List<String> unknownKeys() {
        return values.keySet().stream().filter(key -> !known.contains(key)).sorted().map(this::pathOf).toList();
    }

    private Object take(String key) {
        known.add(key);
        return values.get(key);
    }
}
