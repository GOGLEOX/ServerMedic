package com.gogleox.servermedic.remediation;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * What can be asked for, and the exact types that may be removed for it. Anything not named here is
 * kept, so a new or modded type is never removed by accident.
 */
public enum Category {
    ITEMS("minecraft:item"),
    XP("minecraft:experience_orb"),
    /** Tridents, spectral arrows and anything that explodes or teleports are left out on purpose. */
    PROJECTILES("minecraft:arrow"),
    /**
     * Common monsters and bats. Skeletons always hold a bow, so they would be kept as equipped anyway.
     * Farm animals, fish and anything else a player may have collected are left out.
     */
    MOBS("minecraft:zombie", "minecraft:husk", "minecraft:drowned", "minecraft:creeper", "minecraft:spider",
            "minecraft:cave_spider", "minecraft:slime", "minecraft:magma_cube", "minecraft:silverfish",
            "minecraft:endermite", "minecraft:phantom", "minecraft:enderman", "minecraft:blaze",
            "minecraft:ghast", "minecraft:bat"),
    VEHICLES("minecraft:boat", "minecraft:minecart"),
    /** All of the above. */
    ENTITIES;

    private final Set<String> own;

    Category(String... types) {
        own = Set.of(types);
    }

    public Set<String> types() {
        return this != ENTITIES ? own
                : Arrays.stream(values()).flatMap(category -> category.own.stream()).collect(Collectors.toSet());
    }

    boolean allows(String type) {
        if (this != ENTITIES) {
            return own.contains(type);
        }
        for (Category category : values()) {
            if (category.own.contains(type)) {
                return true;
            }
        }
        return false;
    }

    public String word() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static Optional<Category> of(String word) {
        return Arrays.stream(values()).filter(category -> category.word().equals(word)).findFirst();
    }

    public static List<String> words() {
        return Arrays.stream(values()).map(Category::word).toList();
    }
}
