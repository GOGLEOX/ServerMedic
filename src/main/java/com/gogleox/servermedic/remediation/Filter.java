package com.gogleox.servermedic.remediation;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Narrows a cleanup down. It can only take things out, never add any.
 *
 * @param type      only this entity type, or null
 * @param namespace only items, or else entity types, whose ID starts with this, or null
 * @param item      only this item, or null
 * @param exclude   entity types and items to leave alone
 * @param minAge    in ticks, 0 for none
 * @param max       the most to remove, 0 for the limit in the config
 */
public record Filter(String type, String namespace, String item, List<String> exclude, int minAge, int max) {
    public static final Filter NONE = new Filter(null, null, null, List.of(), 0, 0);
    public static final List<String> KEYS =
            List.of("type=", "namespace=", "item=", "exclude=", "min_age=", "max=");

    static final int TICKS_PER_SECOND = 20;
    private static final int MAX_LENGTH = 512;
    private static final int MAX_EXCLUDED = 8;
    private static final int MAX_AGE_SECONDS = 86_400;
    private static final Pattern NUMBER = Pattern.compile("[0-9]{1,6}");

    /**
     * Reads words like {@code type=minecraft:zombie max=50}.
     *
     * @param entityExists whether an entity type with that exact ID is registered
     * @param itemExists   the same for items
     */
    public static Filter parse(String text, Category category, int maximum, Predicate<String> entityExists,
                               Predicate<String> itemExists) throws Refused {
        if (text.length() > MAX_LENGTH) {
            throw new Refused("That filter is too long.");
        }
        String type = null;
        String namespace = null;
        String item = null;
        List<String> exclude = new ArrayList<>();
        int minAge = 0;
        int max = 0;
        Set<String> used = new HashSet<>();
        for (String word : text.strip().split("\\s+")) {
            int split = word.indexOf('=');
            String key = split < 0 ? word : word.substring(0, split + 1);
            String value = word.substring(split + 1);
            if (split < 0 || !KEYS.contains(key)) {
                throw new Refused("Filters look like type=minecraft:zombie. There are type, namespace, item, "
                        + "exclude, min_age and max.");
            }
            if (!used.add(key) && !key.equals("exclude=")) {
                throw new Refused("Use " + key + " only once.");
            }
            switch (key) {
                case "type=" -> {
                    type = known(value, entityExists, "entity type");
                    if (!category.allows(type)) {
                        throw new Refused("Server Medic doesn't remove " + type + " as " + category.word() + ".");
                    }
                }
                case "item=" -> item = known(value, itemExists, "item");
                case "exclude=" -> {
                    exclude.add(known(value, id -> entityExists.test(id) || itemExists.test(id), "entity type or item"));
                    if (exclude.size() > MAX_EXCLUDED) {
                        throw new Refused("At most " + MAX_EXCLUDED + " excludes are allowed.");
                    }
                }
                case "namespace=" -> {
                    if (!value.matches("[a-z0-9_.-]{1,64}")) {
                        throw new Refused("A namespace looks like minecraft.");
                    }
                    namespace = value;
                }
                case "min_age=" -> minAge = number(key, value, MAX_AGE_SECONDS) * TICKS_PER_SECOND;
                default -> max = number(key, value, maximum);
            }
        }
        if (item != null && category != Category.ITEMS) {
            throw new Refused("item= only works for items.");
        }
        return new Filter(type, namespace, item, List.copyOf(exclude), minAge, max);
    }

    private static String known(String id, Predicate<String> exists, String what) throws Refused {
        if (!exists.test(id)) {
            throw new Refused("There is no " + what + " with that exact ID. It looks like minecraft:name.");
        }
        return id;
    }

    private static int number(String key, String value, int maximum) throws Refused {
        if (NUMBER.matcher(value).matches()) {
            int number = Integer.parseInt(value);
            if (number >= 1 && number <= maximum) {
                return number;
            }
        }
        throw new Refused(key + " takes a whole number from 1 to " + maximum + ".");
    }

    boolean matches(Facts facts) {
        String id = facts.item() == null ? facts.type() : facts.item();
        return (type == null || type.equals(facts.type()))
                && (item == null || item.equals(facts.item()))
                && (namespace == null || id.startsWith(namespace + ":"))
                && !exclude.contains(facts.type())
                && (facts.item() == null || !exclude.contains(facts.item()));
    }

    /** The same words the command takes, or empty text. */
    @Override
    public String toString() {
        List<String> words = new ArrayList<>();
        if (type != null) {
            words.add("type=" + type);
        }
        if (namespace != null) {
            words.add("namespace=" + namespace);
        }
        if (item != null) {
            words.add("item=" + item);
        }
        exclude.forEach(id -> words.add("exclude=" + id));
        if (minAge > 0) {
            words.add("min_age=" + minAge / TICKS_PER_SECOND);
        }
        if (max > 0) {
            words.add("max=" + max);
        }
        return String.join(" ", words);
    }
}
