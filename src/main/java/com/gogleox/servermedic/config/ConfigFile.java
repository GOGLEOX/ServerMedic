package com.gogleox.servermedic.config;

import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.electronwill.nightconfig.core.io.ParsingException;
import com.electronwill.nightconfig.toml.TomlParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Loads {@code <world>/serverconfig/servermedic-server.toml}, the usual Forge location.
 *
 * <p>The file is read directly rather than registered as a Forge SERVER config. Forge would replace
 * invalid values with defaults, reload the file whenever it changes, and send its contents to every
 * Forge client that joins.
 */
public final class ConfigFile {
    public static final String NAME = "servermedic-server.toml";
    private static final String DEFAULT_RESOURCE = "/servermedic/default-config.toml";
    private static final long MAX_BYTES = 256 * 1024;

    private ConfigFile() {
    }

    /**
     * Reads the world's config. A missing file is created first, from {@code defaultconfigs} if the
     * modpack ships one there. An existing file is never written to.
     */
    public static ConfigResult load(Path serverConfigDir, Path defaultConfigsDir) {
        Path file = serverConfigDir.resolve(NAME);
        return guarded(() -> {
            if (Files.notExists(file)) {
                create(file, defaultConfigsDir.resolve(NAME));
            }
            return read(file);
        });
    }

    /** Reads the config again. Unlike a first start, a missing file is an error and not replaced. */
    public static ConfigResult reload(Path serverConfigDir) {
        Path file = serverConfigDir.resolve(NAME);
        return Files.notExists(file) ? ConfigResult.failed("file is missing") : guarded(() -> read(file));
    }

    private static ConfigResult guarded(FileRead read) {
        try {
            return read.get();
        } catch (CharacterCodingException e) {
            return ConfigResult.failed("file is not valid UTF-8 text");
        } catch (IOException e) {
            // The message may hold a full path, so only the kind of failure is reported.
            return ConfigResult.failed("file could not be read or created (" + e.getClass().getSimpleName() + ")");
        }
    }

    @FunctionalInterface
    private interface FileRead {
        ConfigResult get() throws IOException;
    }

    private static void create(Path file, Path modpackDefault) throws IOException {
        Files.createDirectories(file.getParent());
        if (Files.isRegularFile(modpackDefault)) {
            Files.copy(modpackDefault, file);
            return;
        }
        try (InputStream in = ConfigFile.class.getResourceAsStream(DEFAULT_RESOURCE)) {
            if (in == null) {
                throw new IOException("default config missing from the jar");
            }
            Files.copy(in, file);
        }
    }

    private static ConfigResult read(Path file) throws IOException {
        if (Files.size(file) > MAX_BYTES) {
            return ConfigResult.failed("file is larger than " + MAX_BYTES / 1024 + " KiB");
        }
        String text = Files.readString(file);
        try {
            return ConfigParser.parse(toMap(new TomlParser().parse(text)));
        } catch (ParsingException e) {
            return ConfigResult.failed("not valid TOML: " + e.getMessage());
        }
    }

    private static Map<String, Object> toMap(UnmodifiableConfig config) {
        Map<String, Object> map = new HashMap<>();
        config.valueMap().forEach((key, value) -> map.put(key, plain(value)));
        return map;
    }

    private static Object plain(Object value) {
        if (value instanceof UnmodifiableConfig table) {
            return toMap(table);
        }
        if (value instanceof List<?> list) {
            return list.stream().map(ConfigFile::plain).toList();
        }
        return value;
    }
}
