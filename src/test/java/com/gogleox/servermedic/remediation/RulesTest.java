package com.gogleox.servermedic.remediation;

import com.gogleox.servermedic.config.ConfigParser;
import com.gogleox.servermedic.config.MedicConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.gogleox.servermedic.remediation.FakeRealm.WORLD;
import static com.gogleox.servermedic.remediation.FakeRealm.item;
import static com.gogleox.servermedic.remediation.FakeRealm.mob;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RulesTest {
    private static MedicConfig.Protection config(Map<String, Object> protection) {
        return ConfigParser.parse(Map.of("remediation", Map.of("protection", protection))).config().orElseThrow()
                .remediation().protection();
    }

    private static Protection judge(Facts facts, Map<String, Object> protection) {
        return Rules.reasonToKeep(facts, Category.ENTITIES, Filter.NONE, WORLD, config(protection));
    }

    private static Protection judge(Facts facts) {
        return judge(facts, Map.of());
    }

    private static Facts aged(Category category, String type, int age) {
        return new Facts(category, type, category == Category.ITEMS ? "minecraft:dirt" : null, "", 0, 0, 0, age,
                Double.POSITIVE_INFINITY, Set.of());
    }

    @Test
    void ordinaryThingsMayGo() {
        assertNull(judge(item(0, 0)));
        assertNull(judge(mob("minecraft:zombie")));
        assertNull(judge(aged(Category.XP, "minecraft:experience_orb", 2400)));
        assertNull(judge(aged(Category.PROJECTILES, "minecraft:arrow", 200)));
        assertNull(judge(aged(Category.VEHICLES, "minecraft:boat", -1)));
    }

    @ParameterizedTest
    @EnumSource(Protection.class)
    void anyReasonSeenOnTheEntityKeepsIt(Protection reason) {
        assertEquals(reason, judge(mob("minecraft:zombie", reason)));
    }

    @Test
    void onlyNamedAndPersistentCanBeAllowed() {
        Map<String, Object> loose = Map.of("protect_named", false, "protect_persistent", false,
                "protect_villagers", false);
        for (Protection reason : Protection.values()) {
            boolean allowed = reason == Protection.NAMED || reason == Protection.PERSISTENT;
            assertEquals(allowed ? null : reason, judge(mob("minecraft:zombie", reason), loose), reason.name());
        }
        // Not even then, if there is a second reason.
        assertEquals(Protection.EQUIPPED,
                judge(mob("minecraft:zombie", Protection.NAMED, Protection.EQUIPPED), loose));
    }

    @ParameterizedTest
    @ValueSource(strings = {"minecraft:villager", "minecraft:cow", "minecraft:wolf", "minecraft:player",
            "minecraft:wither", "minecraft:item_frame", "minecraft:chest_minecart", "minecraft:chest_boat",
            "minecraft:trident", "minecraft:tnt", "minecraft:skeleton", "minecraft:iron_golem", "othermod:zombie",
            "minecraft:something_new"})
    void typesThatAreNotListedStay(String type) {
        assertEquals(Protection.UNLISTED, judge(mob(type)));
    }

    @Test
    void aCategoryOnlyCoversItsOwnTypes() {
        for (Category category : Category.values()) {
            boolean covers = category == Category.MOBS || category == Category.ENTITIES;
            assertEquals(covers ? null : Protection.UNLISTED, Rules.reasonToKeep(mob("minecraft:zombie"), category,
                    Filter.NONE, WORLD, config(Map.of())), category.name());
        }
    }

    @Test
    void ageMustBeKnownAndHighEnough() {
        assertEquals(Protection.RECENT, judge(aged(Category.ITEMS, "minecraft:item", 2399)));
        assertNull(judge(aged(Category.ITEMS, "minecraft:item", 2400)));
        assertEquals(Protection.AGE_UNKNOWN, judge(aged(Category.ITEMS, "minecraft:item", -1)));
        assertEquals(Protection.RECENT, judge(aged(Category.XP, "minecraft:experience_orb", 100)));
        assertEquals(Protection.RECENT, judge(aged(Category.PROJECTILES, "minecraft:arrow", 199)));
        // Turning the age off doesn't turn an unknown one into a known one.
        Map<String, Object> none = Map.of("minimum_item_age_seconds", 0);
        assertNull(judge(aged(Category.ITEMS, "minecraft:item", 0), none));
        assertEquals(Protection.AGE_UNKNOWN, judge(aged(Category.ITEMS, "minecraft:item", -1), none));
    }

    @Test
    void askingForAnAgeKeepsWhateverHasNone() throws Refused {
        Filter filter = Filter.parse("min_age=300", Category.ENTITIES, 1000, id -> true, id -> true);
        assertEquals(Protection.AGE_UNKNOWN,
                Rules.reasonToKeep(mob("minecraft:zombie"), Category.ENTITIES, filter, WORLD, config(Map.of())));
        assertEquals(Protection.RECENT, Rules.reasonToKeep(aged(Category.ITEMS, "minecraft:item", 5999),
                Category.ENTITIES, filter, WORLD, config(Map.of())));
        assertNull(Rules.reasonToKeep(aged(Category.ITEMS, "minecraft:item", 6000),
                Category.ENTITIES, filter, WORLD, config(Map.of())));
    }

    @Test
    void theConfigCanProtectMore() {
        assertEquals(Protection.CONFIGURED,
                judge(item(0, 0), Map.of("protected_item_ids", List.of("minecraft:dirt"))));
        assertEquals(Protection.CONFIGURED,
                judge(item(0, 0), Map.of("protected_namespaces", List.of("minecraft"))));
        assertEquals(Protection.CONFIGURED,
                judge(mob("minecraft:zombie"), Map.of("protected_entity_types", List.of("minecraft:zombie"))));
        assertNull(judge(item(0, 0), Map.of("protected_item_ids", List.of("minecraft:dirt_path"))));
    }

    @Test
    void zonesCoverBothCorners() {
        Map<String, Object> zone = Map.of("protected_zones", List.of(WORLD + " 10 20 -10 -20"));
        assertEquals(Protection.ZONE, judge(item(10.9, 20.9), zone));
        assertEquals(Protection.ZONE, judge(item(-10, -20), zone));
        assertNull(judge(item(11, 0), zone));
        assertNull(judge(item(0, -20.1), zone));
        assertNull(Rules.reasonToKeep(item(0, 0), Category.ITEMS, Filter.NONE, "minecraft:the_nether", config(zone)));
    }

    @Test
    void playersKeepWhatIsAroundThem() {
        Facts far = item(0, 0);
        for (double distance : new double[] {0, 31.9, Double.NaN}) {
            Facts near = new Facts(far.category(), far.type(), far.item(), far.mark(), 0, 0, 0, far.age(), distance, Set.of());
            assertEquals(Protection.NEAR_PLAYER, judge(near));
            assertNull(judge(near, Map.of("minimum_player_distance_blocks", 0)));
        }
        assertNull(judge(new Facts(far.category(), far.type(), far.item(), far.mark(), 0, 0, 0, far.age(), 32, Set.of())));
    }

    @Test
    void areasEndWhereTheySay() {
        Area radius = Area.radius(WORLD, 0, 64, 0, 10);
        assertTrue(radius.contains(10, 64, 0));
        assertFalse(radius.contains(10, 65, 0));
        assertEquals(-1, radius.minChunkX());
        assertEquals(0, radius.maxChunkZ());
        Area chunk = Area.chunk(WORLD, -1, 2);
        assertTrue(chunk.contains(-0.1, 300, 32));
        assertTrue(chunk.contains(-16, -64, 47.9));
        assertFalse(chunk.contains(0, 64, 32));
        assertFalse(chunk.contains(-16.1, 64, 32));
        assertEquals("chunk minecraft:overworld -1 2", chunk.toString());
    }

    @Test
    void filtersAreReadBackTheSame() throws Refused {
        String text = "type=minecraft:item namespace=minecraft item=minecraft:dirt exclude=minecraft:stone min_age=300 max=50";
        Filter filter = Filter.parse(text, Category.ITEMS, 1000, id -> true, id -> true);
        assertEquals(text, filter.toString());
        assertTrue(filter.matches(item(0, 0)));
        Facts stone = new Facts(Category.ITEMS, "minecraft:item", "minecraft:stone", "", 0, 0, 0, 1, 1, Set.of());
        assertFalse(filter.matches(stone));
        assertFalse(Filter.parse("exclude=minecraft:dirt", Category.ITEMS, 9, id -> true, id -> true).matches(item(0, 0)));
        assertFalse(Filter.parse("namespace=mine", Category.ITEMS, 9, id -> true, id -> true).matches(item(0, 0)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "zombie", "type=", "type=minecraft:nothing", "type=minecraft:villager", "max=0", "max=1001",
            "max=-1", "max=99999999999", "min_age=1.5", "max=5 max=6", "item=minecraft:dirt", "nbt={a:1}",
            "namespace=Mine*", "type=@e", "name=.*"})
    void badFiltersAreRefused(String text) {
        assertThrows(Refused.class, () -> Filter.parse(text, Category.MOBS, 1000,
                id -> Set.of("minecraft:zombie", "minecraft:villager").contains(id), id -> id.equals("minecraft:dirt")));
    }
}
