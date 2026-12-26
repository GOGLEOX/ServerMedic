package com.gogleox.servermedic.config;

import java.util.List;
import java.util.Optional;

/** The outcome of reading a config. {@code config} is present only when there are no errors. */
public record ConfigResult(Optional<MedicConfig> config, List<String> errors, List<String> warnings) {

    ConfigResult(MedicConfig config, List<String> errors, List<String> warnings) {
        this(errors.isEmpty() ? Optional.of(config) : Optional.empty(), List.copyOf(errors), List.copyOf(warnings));
    }

    public static ConfigResult failed(String error) {
        return new ConfigResult(Optional.empty(), List.of(error), List.of());
    }
}
