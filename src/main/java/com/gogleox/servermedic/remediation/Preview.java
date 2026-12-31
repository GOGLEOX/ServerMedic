package com.gogleox.servermedic.remediation;

import com.gogleox.servermedic.budget.Job;
import com.gogleox.servermedic.config.MedicConfig;
import com.gogleox.servermedic.remediation.Plan.Candidate;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** Lists what a cleanup would remove, and changes nothing. */
public final class Preview implements Job {
    /** Looking at an item reads its saved data, which takes a few microseconds. */
    private static final int LOOKS_PER_STEP = 10;
    private static final int MAX_PER_CHUNK = 20_000;

    private final long id;
    private final Operator owner;
    private final Category category;
    private final Area area;
    private final Filter filter;
    private final MedicConfig.Protection protection;
    private final int cap;
    private final Realm realm;
    private final LongSupplier clock;
    private final long deadline;
    private final Consumer<Preview> onEnd;

    private final Deque<int[]> chunks = new ArrayDeque<>();
    private final int chunksInArea;
    private final Deque<UUID> waiting = new ArrayDeque<>();
    private final List<Candidate> candidates = new ArrayList<>();
    private final Map<Protection, Integer> kept = new EnumMap<>(Protection.class);
    private int missing;
    private boolean cutOff;
    private boolean ended;
    private String failure;
    private String partial;

    /**
     * @param cap   the most candidates to list
     * @param nanos how long it may take
     * @param onEnd told once, however it ends
     */
    Preview(long id, Operator owner, Category category, Area area, Filter filter, MedicConfig.Protection protection,
            int cap, Realm realm, LongSupplier clock, long nanos, Consumer<Preview> onEnd) {
        this.id = id;
        this.owner = owner;
        this.category = category;
        this.area = area;
        this.filter = filter;
        this.protection = protection;
        this.cap = cap;
        this.realm = realm;
        this.clock = clock;
        this.deadline = clock.getAsLong() + nanos;
        this.onEnd = onEnd;
        if (area.kind() == Area.Kind.DIMENSION) {
            chunks.addAll(realm.loadedChunks(area.dimension()));
            chunksInArea = chunks.size();
        } else {
            for (int x = area.minChunkX(); x <= area.maxChunkX(); x++) {
                for (int z = area.minChunkZ(); z <= area.maxChunkZ(); z++) {
                    chunks.add(new int[] {x, z});
                }
            }
            chunksInArea = chunks.size();
        }
    }

    @Override
    public boolean step() {
        if (clock.getAsLong() - deadline >= 0) {
            return end(null, "it took too long");
        }
        if (waiting.isEmpty()) {
            if (chunks.isEmpty()) {
                return end(null, null);
            }
            list(chunks.poll());
            return false;
        }
        for (int i = 0; i < LOOKS_PER_STEP && !waiting.isEmpty(); i++) {
            if (candidates.size() == cap) {
                return end(null, "the limit of " + cap + " was reached");
            }
            look(waiting.poll());
        }
        return false;
    }

    private void list(int[] chunk) {
        List<UUID> found = realm.list(area.dimension(), chunk[0], chunk[1], category, MAX_PER_CHUNK);
        if (found == null) {
            missing++;
            return;
        }
        cutOff |= found.size() == MAX_PER_CHUNK;
        waiting.addAll(found);
    }

    private void look(UUID entity) {
        Facts facts = realm.look(area.dimension(), entity, protection.protectedTags());
        if (facts == null || !area.contains(facts.x(), facts.y(), facts.z()) || !filter.matches(facts)) {
            return;
        }
        Protection reason = Rules.reasonToKeep(facts, category, filter, area.dimension(), protection);
        if (reason == null) {
            candidates.add(new Candidate(entity, facts.type(), facts.mark()));
        } else {
            kept.merge(reason, 1, Integer::sum);
        }
    }

    @Override
    public boolean passedOver() {
        return clock.getAsLong() - deadline >= 0 && end("the server is too busy", null);
    }

    @Override
    public void abandoned() {
        end("it was cancelled", null);
    }

    /** @param why what stopped it before it could look at everything, or null */
    private boolean end(String problem, String why) {
        if (!ended) {
            ended = true;
            failure = problem;
            List<String> gaps = new ArrayList<>();
            if (why != null) {
                gaps.add(why);
            }
            if (missing > 0) {
                gaps.add(missing + " of " + chunksInArea + " chunks aren't loaded");
            }
            if (cutOff) {
                gaps.add("one chunk holds too many entities");
            }
            partial = gaps.isEmpty() ? null : String.join(", ", gaps);
            onEnd.accept(this);
        }
        return true;
    }

    public long id() {
        return id;
    }

    Operator owner() {
        return owner;
    }

    boolean ended() {
        return ended;
    }

    /** Why there is no result, or null if there is one. */
    public String failure() {
        return failure;
    }

    Plan toPlan(int generation, Instant now, String token, long expiresAt) {
        return new Plan(id, Plan.Act.CLEAR, owner.id(), generation, now, category, area, filter,
                List.copyOf(candidates), Map.copyOf(kept), partial, token, expiresAt);
    }
}
