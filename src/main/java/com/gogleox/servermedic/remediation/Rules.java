package com.gogleox.servermedic.remediation;

import com.gogleox.servermedic.config.MedicConfig;

import java.util.EnumSet;
import java.util.Set;

/**
 * Decides whether something may be removed. The preview and the cleanup itself both ask here, so
 * nothing can be removed that a preview wouldn't list.
 */
final class Rules {
    /** An arrow this long in the ground, 10 seconds, has done what it was shot for. */
    private static final int ARROW_REST_TICKS = 200;

    private Rules() {
    }

    /** @return why it has to stay, or null if it may be removed */
    static Protection reasonToKeep(Facts facts, Category asked, Filter filter, String dimension,
                                   MedicConfig.Protection config) {
        Set<Protection> reasons = EnumSet.noneOf(Protection.class);
        reasons.addAll(facts.seen());
        if (!config.protectNamed()) {
            reasons.remove(Protection.NAMED);
        }
        if (!config.protectPersistent()) {
            reasons.remove(Protection.PERSISTENT);
        }
        if (!asked.allows(facts.type())) {
            reasons.add(Protection.UNLISTED);
        }
        if (config.protectedEntityTypes().contains(facts.type())
                || config.protectedNamespaces().contains(namespace(facts.type()))
                || facts.item() != null && (config.protectedItemIds().contains(facts.item())
                || config.protectedNamespaces().contains(namespace(facts.item())))) {
            reasons.add(Protection.CONFIGURED);
        }
        if (config.protectedZones().stream().anyMatch(zone -> zone.contains(dimension, facts.x(), facts.z()))) {
            reasons.add(Protection.ZONE);
        }
        // Written so that a distance that isn't a number counts as close.
        if (config.minimumPlayerDistanceBlocks() > 0
                && !(facts.playerDistance() >= config.minimumPlayerDistanceBlocks())) {
            reasons.add(Protection.NEAR_PLAYER);
        }
        int needed = Math.max(filter.minAge(), switch (facts.category()) {
            case ITEMS, XP -> config.minimumItemAgeSeconds() * Filter.TICKS_PER_SECOND;
            case PROJECTILES -> ARROW_REST_TICKS;
            default -> 0;
        });
        boolean ages = facts.category() == Category.ITEMS || facts.category() == Category.XP
                || facts.category() == Category.PROJECTILES;
        if (facts.age() < 0) {
            if (needed > 0 || ages) {
                reasons.add(Protection.AGE_UNKNOWN);
            }
        } else if (facts.age() < needed) {
            reasons.add(Protection.RECENT);
        }
        return reasons.isEmpty() ? null : reasons.iterator().next();
    }

    private static String namespace(String id) {
        return id.substring(0, Math.max(0, id.indexOf(':')));
    }
}
