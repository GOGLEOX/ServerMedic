package com.gogleox.servermedic.remediation;

import com.gogleox.servermedic.budget.WorkScheduler;
import com.gogleox.servermedic.config.MedicConfig;
import com.gogleox.servermedic.log.EventLog;
import com.gogleox.servermedic.remediation.Plan.Act;
import com.google.gson.JsonObject;

import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Everything that changes the world goes through here: preview, confirmation, a line in the audit log
 * that is safely on disk, and only then the work itself, one operation at a time. Used on the server
 * thread only.
 */
public final class Operations {
    static final String AUDIT_MISSING = "a file of the audit log is missing";
    static final String STATE_MISSING = "the file " + StopSwitch.NAME + " is missing";
    private static final int MAX_PLANS = 4;
    private static final int MAX_REFUSALS_PER_MINUTE = 10;
    private static final Duration SAVE_COOLDOWN = Duration.ofMinutes(5);
    private static final String TOKEN_LETTERS = "abcdefghjkmnpqrstuvwxyz23456789";
    private static final int TOKEN_LENGTH = 8;
    private static final String NOT_VALID = "That code isn't valid. It may have expired, been used, or belong to a "
            + "preview by somebody else.";

    private final Realm realm;
    private final Supplier<WorkScheduler> scheduler;
    private final LongSupplier clock;
    private final Supplier<JsonObject> observed;
    private final Consumer<RuntimeException> onFailure;
    private final SecureRandom random = new SecureRandom();
    private final AuditFile file;
    private final Audit audit;
    private final StopSwitch stop;
    private final AuditLines lines = new AuditLines(UUID.randomUUID());
    private final HourlyCap hour = new HourlyCap();
    /** The newest plan of everyone who asked, by owner. */
    private final Map<String, Plan> plans = new LinkedHashMap<>();
    private final Map<String, Preview> previews = new LinkedHashMap<>();

    private MedicConfig config;
    private int generation;
    private long nextId;
    private long tick;
    private Execution active;
    private Execution last;
    private boolean unusable;
    private boolean checking;
    private boolean closed;
    private long lastSave;
    private boolean saved;
    private long minuteStart;
    private int refusals;

    /**
     * Reads the state of the last run. Trouble with it turns removals off and nothing else.
     *
     * @param observed what is known about the server right now, for the audit log
     */
    public Operations(Path folder, Executor disk, Realm realm, Supplier<WorkScheduler> scheduler, LongSupplier clock,
                      Supplier<JsonObject> observed, Consumer<RuntimeException> onFailure, MedicConfig config) {
        this.realm = realm;
        this.scheduler = scheduler;
        this.clock = clock;
        this.observed = observed;
        this.onFailure = onFailure;
        this.config = config;
        lines.configure(config.toString(), generation);
        file = new AuditFile(folder.resolve("audit"));
        file.limits(config.storage().auditMaximumRecords(), config.storage().auditRetentionDays());
        stop = new StopSwitch(folder, disk);
        Instant now = Instant.now();
        AuditFile.Opened opened = file.open(now);
        audit = new Audit(file, disk, opened.newest());
        nextId = opened.nextId();
        unusable = opened.unusable();
        minuteStart = clock.getAsLong();
        takeOver(opened, now);
    }

    private void takeOver(AuditFile.Opened opened, Instant wall) {
        long now = clock.getAsLong();
        opened.outcomes().stream()
                .sorted((a, b) -> AuditFile.at(a).compareTo(AuditFile.at(b)))
                .forEach(outcome -> {
                    // A time in the future means the clock was changed. It counts as just now.
                    long age = Math.max(0, Duration.between(AuditFile.at(outcome), wall).toNanos());
                    hour.add(now - age, count(outcome, "removed") + count(outcome, "failed"));
                });
        String problem = stop.newer() ? "a newer version of Server Medic wrote " + StopSwitch.NAME
                : opened.problem() != null ? opened.problem()
                : opened.newest() < stop.auditFile() ? AUDIT_MISSING
                : opened.newest() > 0 && !stop.found() ? STATE_MISSING
                : null;
        if (problem != null) {
            // What was removed lately isn't certain any more, so the hour counts as used up.
            hour.add(now, config.remediation().maximumEntitiesPerHour());
            if (!opened.unusable() && !stop.newer()) {
                stop.set(new StopSwitch.Stop(problem, null, wall), now);
            }
            EventLog.warn("remediation_stopped", "reason", problem);
        }
        if (stop.newer()) {
            unusable = true;
        }
        if (problem == null && stop.current() != null && stop.current().by() == null) {
            // Found by an earlier start, and nobody has looked at it yet.
            hour.add(now, config.remediation().maximumEntitiesPerHour());
        }
        closeUnfinished(opened, wall, now);
        if (!unusable) {
            stop.auditFile(opened.newest(), now);
        }
    }

    private static int count(JsonObject line, String name) {
        return line.has(name) ? line.get(name).getAsInt() : 0;
    }

    private void closeUnfinished(AuditFile.Opened opened, Instant wall, long now) {
        for (JsonObject intent : opened.unfinished()) {
            long id = AuditFile.id(intent);
            if (audit.unsaved(id) || active != null && active.plan().id() == id) {
                continue;
            }
            EventLog.warn("operation_interrupted", "id", id, "detail", "the server stopped during it, not repeated");
            hour.add(now, count(intent, "cap"));
            record(lines.interrupted(intent, wall));
        }
    }

    /** Takes over new settings. Everything planned or running under the old ones ends. */
    public void configure(MedicConfig next) {
        config = next;
        generation++;
        lines.configure(config.toString(), generation);
        file.limits(config.storage().auditMaximumRecords(), config.storage().auditRetentionDays());
        dropAll("the config was reloaded");
    }

    private void dropAll(String why) {
        plans.clear();
        List.copyOf(previews.values()).forEach(scheduler.get()::cancel);
        previews.clear();
        if (active != null) {
            active.cancel(why);
        }
    }

    /** Runs once per tick. */
    public void update() {
        tick++;
        long now = clock.getAsLong();
        audit.update(now);
        if (!unusable) {
            stop.auditFile(audit.newestFile(), now);
        }
        stop.update(now);
        plans.values().removeIf(plan -> now - plan.expiresAt() >= 0);
        if (active != null) {
            // Ends one that still waits for a slow disk, which the scheduler doesn't know about yet.
            active.passedOver();
        }
    }

    /** Why nothing can be previewed or confirmed right now, or null. */
    public String blocked() {
        return !config.remediation().enabled() ? "it is turned off in the config"
                : unusable ? "the audit log can't be used, see the server log"
                : stop.current() != null ? "the emergency stop is on: " + stop.current().reason()
                : audit.problem() != null ? "the audit log can't be saved: " + audit.problem()
                : null;
    }

    private void requireReady() throws Refused {
        String reason = closed ? "the server is stopping" : blocked();
        if (reason != null) {
            throw new Refused("Not possible, because " + reason + ".");
        }
    }

    /**
     * Starts looking for what a cleanup would remove.
     *
     * @param onEnd told how it ended, with a plan unless it failed or its owner is gone
     * @return its operation number
     */
    public long preview(Operator who, Category category, Area area, Filter filter, PreviewEnd onEnd) throws Refused {
        requireReady();
        MedicConfig.Remediation limits = config.remediation();
        int left = limits.maximumEntitiesPerHour() - usedThisHour();
        if (left <= 0) {
            throw new Refused("The limit of " + limits.maximumEntitiesPerHour() + " removals per hour is used up.");
        }
        makeRoom(who);
        int cap = Math.min(left, limits.maximumEntitiesPerOperation());
        if (filter.max() > 0) {
            cap = Math.min(cap, filter.max());
        }
        Preview preview = new Preview(nextId, who, category, area, filter, limits.protection(), cap, realm, clock,
                timeLimit(), ended -> previewEnded(ended, onEnd));
        if (!scheduler.get().submit(preview)) {
            throw new Refused("Too much work is waiting already. Try again in a moment.");
        }
        previews.put(who.id(), preview);
        return nextId++;
    }

    /** Hears about the end of a preview. */
    @FunctionalInterface
    public interface PreviewEnd {
        /** @param plan null if the preview failed. Its token is null if there is nothing to remove */
        void ended(Preview preview, Plan plan);
    }

    private void makeRoom(Operator who) throws Refused {
        plans.remove(who.id());
        Preview old = previews.remove(who.id());
        if (old != null) {
            scheduler.get().cancel(old);
        }
        if (plans.size() + previews.size() >= MAX_PLANS) {
            throw new Refused("Too many previews are waiting. Try again in a moment.");
        }
    }

    private void previewEnded(Preview preview, PreviewEnd onEnd) {
        previews.remove(preview.owner().id(), preview);
        Plan plan = null;
        if (preview.failure() == null && preview.owner().allowed().getAsBoolean()) {
            plan = preview.toPlan(generation, Instant.now(), token(), expiry());
            if (plan.candidates().isEmpty()) {
                plan = preview.toPlan(generation, plan.previewed(), null, plan.expiresAt());
            }
            plans.put(plan.owner(), plan);
        }
        EventLog.info("preview_ended", "id", preview.id(), "result",
                plan == null ? preview.failure() == null ? "owner is gone" : preview.failure()
                        : plan.candidates().size() + " to remove");
        onEnd.ended(preview, plan);
    }

    /** Plans to take back a /forceload registration. */
    public Plan planUnforce(Operator who, Area chunk) throws Refused {
        requireReady();
        if (!realm.isForced(chunk.dimension(), chunk.minChunkX(), chunk.minChunkZ())) {
            throw new Refused("That chunk isn't registered the way /forceload does it. Server Medic can't release "
                    + "chunks that a player or a mod keeps loaded in another way.");
        }
        return planSingle(who, Act.UNFORCE, chunk);
    }

    /** Plans to save the world. */
    public Plan planSave(Operator who) throws Refused {
        requireReady();
        String problem = realm.saveProblem();
        if (problem != null) {
            throw new Refused("Not possible, because " + problem + ".");
        }
        requireSaveCooldown();
        return planSingle(who, Act.SAVE, null);
    }

    private void requireSaveCooldown() throws Refused {
        long left = SAVE_COOLDOWN.toNanos() - (clock.getAsLong() - lastSave);
        if (saved && left > 0) {
            throw new Refused("The world was saved a moment ago. This is possible again in "
                    + (Duration.ofNanos(left).toSeconds() + 1) + " seconds.");
        }
    }

    private Plan planSingle(Operator who, Act act, Area area) throws Refused {
        makeRoom(who);
        Plan plan = new Plan(nextId++, act, who.id(), generation, Instant.now(), null, area, null, List.of(), Map.of(),
                null, token(), expiry());
        plans.put(who.id(), plan);
        return plan;
    }

    private String token() {
        StringBuilder token = new StringBuilder(TOKEN_LENGTH);
        for (int i = 0; i < TOKEN_LENGTH; i++) {
            token.append(TOKEN_LETTERS.charAt(random.nextInt(TOKEN_LETTERS.length())));
        }
        return token.toString();
    }

    private long expiry() {
        return clock.getAsLong() + Duration.ofSeconds(config.remediation().confirmationTimeoutSeconds()).toNanos();
    }

    private long timeLimit() {
        return Duration.ofSeconds(config.diagnostics().maximumDurationSeconds()).toNanos();
    }

    /** What a token would confirm for this person, if it is theirs and still valid. */
    public Optional<Plan> planFor(String owner, String token) {
        return Optional.ofNullable(plans.get(owner))
                .filter(plan -> plan.token() != null && plan.token().equals(token)
                        && clock.getAsLong() - plan.expiresAt() < 0);
    }

    /**
     * Uses up a token. The work starts once the intent is on disk.
     *
     * @param clear whether this came from the command for cleanups or the one for everything else
     * @param onEnd told once, when it is over
     */
    public Execution confirm(Operator who, String token, boolean clear, Consumer<Execution> onEnd) throws Refused {
        try {
            requireReady();
            Plan plan = planFor(who.id(), token)
                    .filter(found -> clear == (found.act() == Act.CLEAR) && found.generation() == generation)
                    .orElseThrow(() -> new Refused(NOT_VALID));
            if (active != null) {
                throw new Refused("Operation " + active.plan().id() + " is still running. Try again when it is done.");
            }
            plans.remove(who.id());
            if (!who.allowed().getAsBoolean()) {
                throw new Refused("You don't have permission to do that.");
            }
            int limit = config.remediation().maximumEntitiesPerHour();
            if (usedThisHour() + plan.candidates().size() > limit) {
                throw new Refused("That would go over the limit of " + limit + " removals per hour.");
            }
            if (plan.act() == Act.SAVE) {
                requireSaveCooldown();
            }
            return start(plan, who, onEnd);
        } catch (Refused e) {
            refused(who, e.getMessage());
            throw e;
        }
    }

    private void refused(Operator who, String reason) {
        long now = clock.getAsLong();
        if (now - minuteStart >= Duration.ofMinutes(1).toNanos()) {
            minuteStart = now;
            refusals = 0;
        }
        // Enough to notice somebody guessing, without letting them fill the log.
        if (++refusals <= MAX_REFUSALS_PER_MINUTE) {
            EventLog.warn("confirm_refused", "actor", who.id(), "reason", reason);
            record(lines.event("refused", who.id(), reason, Instant.now()));
        }
    }

    private Execution start(Plan plan, Operator who, Consumer<Execution> onEnd) {
        boolean[] stored = {true};
        Execution execution = new Execution(plan, who, config.remediation().protection(),
                config.remediation().maximumEntitiesPerTick(), realm, () -> gate(plan, who), () -> tick, clock,
                timeLimit(), ended -> ended(ended, stored[0], onEnd));
        active = execution;
        stop.prepare(clock.getAsLong());
        audit.intent(lines.intent(plan, observed.get(), Instant.now()), clock.getAsLong(), problem -> {
            if (problem != null) {
                stored[0] = false;
                execution.end(Execution.State.FAILED, "the audit log can't be saved: " + problem);
                return;
            }
            // A lot may have happened while the disk was busy.
            String closedGate = execution.state() != Execution.State.RUNNING ? null : gate(plan, who);
            if (closedGate != null) {
                execution.end(Execution.State.STOPPED, closedGate);
            } else if (execution.state() == Execution.State.RUNNING) {
                EventLog.info("operation_started", "id", plan.id(), "actor", plan.owner(), "action", plan.act().word(),
                        "target", plan.describe(), "cap", plan.candidates().size());
                if (!scheduler.get().submit(execution)) {
                    execution.end(Execution.State.STOPPED, "too much work is waiting");
                }
            }
        });
        return execution;
    }

    private String gate(Plan plan, Operator who) {
        String reason = closed ? "the server is stopping" : blocked();
        return reason != null ? reason
                : plan.generation() != generation ? "the config was reloaded"
                : !who.allowed().getAsBoolean() ? "whoever confirmed it left or lost permission"
                : null;
    }

    private void ended(Execution execution, boolean intentStored, Consumer<Execution> onEnd) {
        active = null;
        last = execution;
        long now = clock.getAsLong();
        if (execution.plan().act() == Act.CLEAR) {
            // One that failed may be gone all the same.
            hour.add(now, execution.removed() + execution.failed());
        } else if (execution.plan().act() == Act.SAVE && execution.processed() > 0) {
            saved = true;
            lastSave = now;
        }
        EventLog.info("operation_ended", "id", execution.plan().id(), "state", execution.state(),
                "reason", execution.reason() == null ? "none" : execution.reason(),
                "removed", execution.removed(), "failed", execution.failed(), "skipped", execution.skipped());
        record(intentStored
                ? lines.outcome(execution, observed.get(), Instant.now())
                : lines.event("refused", execution.plan().owner(), execution.reason(), Instant.now()));
        if (execution.error() != null) {
            onFailure.accept(execution.error());
        }
        onEnd.accept(execution);
    }

    private void record(JsonObject line) {
        if (unusable) {
            EventLog.warn("audit_lost", "line", line);
        } else {
            stop.prepare(clock.getAsLong());
            audit.record(line, clock.getAsLong());
        }
    }

    /** Stops a preview, a plan or the running operation. What was removed already stays removed. */
    public void cancel(long id) throws Refused {
        for (Preview preview : List.copyOf(previews.values())) {
            if (preview.id() == id) {
                scheduler.get().cancel(preview);
                return;
            }
        }
        if (plans.values().removeIf(plan -> plan.id() == id)) {
            return;
        }
        if (active == null || active.plan().id() != id) {
            throw new Refused("There is no operation " + id + " to cancel.");
        }
        active.cancel("it was cancelled");
    }

    /** Ends everything and keeps it that way, also after a restart, until {@link #resume}. */
    public void stop(Operator who) throws Refused {
        if (stop.current() != null) {
            throw new Refused("The emergency stop is on already.");
        }
        if (stop.newer()) {
            throw new Refused("Nothing can run anyway, because " + blocked() + ".");
        }
        stop.set(new StopSwitch.Stop("someone used /medic emergency stop", who.id(), Instant.now()), clock.getAsLong());
        dropAll("the emergency stop was used");
        EventLog.warn("emergency_stop", "actor", who.id());
        record(lines.event("emergency_stop", who.id(), null, Instant.now()));
    }

    /**
     * Checks the audit log and lifts the emergency stop if it is sound. Nothing that was stopped starts again.
     *
     * @param done told null if it worked, or else why not
     */
    public void resume(Operator who, Consumer<String> done) throws Refused {
        if (stop.current() == null && audit.problem() == null && !unusable) {
            throw new Refused("The emergency stop isn't on.");
        }
        if (stop.newer()) {
            throw new Refused("Not possible, because a newer version of Server Medic wrote " + StopSwitch.NAME + ".");
        }
        if (checking || active != null) {
            throw new Refused("Something is still running. Try again in a moment.");
        }
        checking = audit.check(opened -> {
            checking = false;
            done.accept(checked(who, opened));
        });
        if (!checking) {
            throw new Refused("The disk is busy. Try again in a moment.");
        }
    }

    private String checked(Operator who, AuditFile.Opened opened) {
        if (!who.allowed().getAsBoolean()) {
            return "you no longer have permission";
        }
        long now = clock.getAsLong();
        Instant wall = Instant.now();
        unusable = opened.unusable();
        if (unusable) {
            return opened.problem();
        }
        nextId = Math.max(nextId, opened.nextId());
        String before = stop.current() == null ? null : stop.current().reason();
        String problem = opened.problem() != null ? opened.problem()
                : opened.newest() < stop.auditFile() ? AUDIT_MISSING : null;
        closeUnfinished(opened, wall, now);
        // The owner has seen a reason that was there before, and running the command accepts it.
        if (problem != null && !problem.equals(before)) {
            stop.set(new StopSwitch.Stop(problem, null, wall), now);
            hour.add(now, config.remediation().maximumEntitiesPerHour());
            return problem + ". Look at it, then use the command again to accept that";
        }
        audit.retry();
        stop.auditFile(opened.newest(), now);
        stop.set(null, now);
        EventLog.info("emergency_resume", "actor", who.id());
        record(lines.event("emergency_resume", who.id(), before, wall));
        return null;
    }

    /** Reads a page of the audit log. @return false if the disk is busy */
    public boolean history(int skip, int most, Consumer<AuditFile.Entries> done) {
        return audit.entries(skip, most, done);
    }

    /** Call before the disk thread is closed. */
    public void beforeStop() {
        closed = true;
        dropAll("the server stopped");
    }

    /** Call after the disk thread has finished. */
    public void finish() {
        audit.finish();
        stop.finish(clock.getAsLong());
    }

    public int usedThisHour() {
        return hour.used(clock.getAsLong());
    }

    public Optional<Plan> plan(String owner) {
        return Optional.ofNullable(plans.get(owner)).filter(plan -> clock.getAsLong() - plan.expiresAt() < 0);
    }

    public Optional<Preview> preview(String owner) {
        return Optional.ofNullable(previews.get(owner));
    }

    public Optional<Execution> active() {
        return Optional.ofNullable(active);
    }

    /** The last operation that ended since the server started. */
    public Optional<Execution> last() {
        return Optional.ofNullable(last);
    }

    /** What could not be saved, or null. */
    public String storageProblem() {
        return audit.problem() != null ? audit.problem() : stop.problem();
    }
}
