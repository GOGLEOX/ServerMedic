package com.gogleox.servermedic.command;

import com.gogleox.servermedic.MedicRuntime;
import com.gogleox.servermedic.budget.WorkScheduler;
import com.gogleox.servermedic.config.MedicConfig;
import com.gogleox.servermedic.config.Zone;
import com.gogleox.servermedic.diagnostic.Scan;
import com.gogleox.servermedic.incident.Severity;
import com.gogleox.servermedic.permission.Action;
import com.gogleox.servermedic.permission.Actor;
import com.gogleox.servermedic.permission.Actors;
import com.gogleox.servermedic.remediation.Area;
import com.gogleox.servermedic.remediation.Category;
import com.gogleox.servermedic.remediation.Execution;
import com.gogleox.servermedic.remediation.Filter;
import com.gogleox.servermedic.remediation.Operations;
import com.gogleox.servermedic.remediation.Operator;
import com.gogleox.servermedic.remediation.Plan;
import com.gogleox.servermedic.remediation.Protection;
import com.gogleox.servermedic.remediation.Refused;
import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.DimensionArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.IForgeRegistry;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.IntStream;

/** The commands that change the world. Each one shows a preview first and needs a confirmation. */
final class CleanupCommands {
    private static final String PLAYER = "player:";
    private static final int SHOWN = 6;

    private static final SuggestionProvider<CommandSourceStack> CATEGORIES =
            (context, builder) -> SharedSuggestionProvider.suggest(Category.words(), builder);
    private static final SuggestionProvider<CommandSourceStack> FILTERS = (context, builder) -> {
        // Only the last word is still being typed.
        int word = builder.getRemaining().lastIndexOf(' ') + 1;
        return SharedSuggestionProvider.suggest(Filter.KEYS, builder.createOffset(builder.getStart() + word));
    };

    private final Nodes nodes;

    CleanupCommands(Nodes nodes) {
        this.nodes = nodes;
    }

    void addTo(LiteralArgumentBuilder<CommandSourceStack> medic) {
        Action clear = Action.REMEDIATE;
        medic.then(nodes.literal("clear", clear)
                .then(nodes.literal("preview", clear)
                        .then(Commands.argument("category", StringArgumentType.word()).suggests(CATEGORIES)
                                .then(Commands.literal("radius").then(dimension()
                                        .then(Commands.argument("center", BlockPosArgument.blockPos())
                                                .then(filtered(nodes.argument("radius",
                                                        IntegerArgumentType.integer(1, Area.MAX_RADIUS), clear,
                                                        (context, current) -> preview(context, current, radius(context))),
                                                        CleanupCommands::radius)))))
                                .then(Commands.literal("chunk").then(dimension()
                                        .then(Commands.argument("chunkX", DiagnoseCommands.chunkRange())
                                                .then(filtered(nodes.argument("chunkZ", DiagnoseCommands.chunkRange(), clear,
                                                        (context, current) -> preview(context, current, chunk(context))),
                                                        CleanupCommands::chunk)))))
                                .then(Commands.literal("dimension").then(filtered(nodes.argument("dimension",
                                        DimensionArgument.dimension(), clear,
                                        (context, current) -> preview(context, current, whole(context))),
                                        CleanupCommands::whole)))))
                .then(nodes.literal("confirm", clear).then(nodes.argument("code", StringArgumentType.word(), clear,
                        (context, current) -> confirm(context, current, true))))
                .then(nodes.literal("cancel", clear).then(nodes.argument("id", LongArgumentType.longArg(1), clear,
                        CleanupCommands::cancel))));
        medic.then(nodes.literal("remediate", clear, Action.AUDIT, Action.CONFIGURE)
                .executes(nodes.guarded(clear, this::status))
                .then(nodes.node("recommend", clear, CleanupCommands::recommend))
                .then(nodes.literal("confirm", Action.CONFIGURE)
                        .then(nodes.argument("code", StringArgumentType.word(), Action.CONFIGURE,
                                (context, current) -> confirm(context, current, false))))
                .then(nodes.node("history", Action.AUDIT, (context, current) -> history(context, current, 1))
                        .then(nodes.argument("page", IntegerArgumentType.integer(1, 100_000), Action.AUDIT,
                                (context, current) -> history(context, current,
                                        IntegerArgumentType.getInteger(context, "page"))))));
        medic.then(nodes.literal("chunks", Action.DIAGNOSE, Action.CONFIGURE)
                .then(nodes.literal("unforce", Action.CONFIGURE).then(nodes.literal("preview", Action.CONFIGURE)
                        .then(dimension().then(Commands.argument("chunkX", DiagnoseCommands.chunkRange())
                                .then(nodes.argument("chunkZ", DiagnoseCommands.chunkRange(), Action.CONFIGURE,
                                        this::unforce)))))));
        medic.then(nodes.literal("save", Action.CONFIGURE)
                .then(nodes.node("preview", Action.CONFIGURE, this::save)));
        medic.then(nodes.literal("protect", clear).then(nodes.node("list", clear, CleanupCommands::protections)));
        medic.then(nodes.node("limits", Action.VIEW, CleanupCommands::limits));
        medic.then(nodes.literal("emergency", Action.EMERGENCY, Action.CONFIGURE)
                .then(nodes.node("stop", Action.EMERGENCY, this::stop))
                .then(nodes.node("resume", Action.CONFIGURE, this::resume)));
    }

    private static ArgumentBuilder<CommandSourceStack, ?> dimension() {
        return Commands.argument("dimension", DimensionArgument.dimension());
    }

    @FunctionalInterface
    private interface AreaReader {
        Area read(CommandContext<CommandSourceStack> context) throws CommandSyntaxException;
    }

    private ArgumentBuilder<CommandSourceStack, ?> filtered(ArgumentBuilder<CommandSourceStack, ?> scope,
                                                            AreaReader area) {
        return scope.then(nodes.argument("filters", StringArgumentType.greedyString(), Action.REMEDIATE,
                (context, current) -> preview(context, current, area.read(context))).suggests(FILTERS));
    }

    private static Area radius(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        BlockPos center = BlockPosArgument.getBlockPos(context, "center");
        return Area.radius(DiagnoseCommands.dimension(context), center.getX() + 0.5, center.getY() + 0.5,
                center.getZ() + 0.5, IntegerArgumentType.getInteger(context, "radius"));
    }

    private static Area chunk(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        return Area.chunk(DiagnoseCommands.dimension(context), IntegerArgumentType.getInteger(context, "chunkX"),
                IntegerArgumentType.getInteger(context, "chunkZ"));
    }

    private static Area whole(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        return Area.dimension(DiagnoseCommands.dimension(context));
    }

    /** Whoever runs the command, reduced to an ID, so that no player is held on to. */
    private Operator operator(CommandSourceStack source, MedicRuntime current, Action action) {
        MinecraftServer server = source.getServer();
        UUID player = source.getEntity() instanceof ServerPlayer asking ? asking.getUUID() : null;
        String id = player != null ? PLAYER + player
                : Actors.of(source).kind() == Actor.Kind.RCON ? "rcon" : "console";
        return new Operator(id, () -> {
            CommandSourceStack now = listener(server, player);
            return now != null && nodes.stillAllows(now, current, action);
        });
    }

    private static CommandSourceStack listener(MinecraftServer server, UUID player) {
        if (player == null) {
            return server.createCommandSourceStack();
        }
        ServerPlayer online = server.getPlayerList().getPlayer(player);
        return online == null ? null : online.createCommandSourceStack();
    }

    /** Sends something later to whoever ran the command, if they are still there and still allowed. */
    private Consumer<Consumer<CommandSourceStack>> later(CommandSourceStack source, MedicRuntime current,
                                                         Action action) {
        MinecraftServer server = source.getServer();
        UUID player = source.getEntity() instanceof ServerPlayer asking ? asking.getUUID() : null;
        return message -> {
            CommandSourceStack listener = listener(server, player);
            if (listener != null && nodes.stillAllows(listener, current, action)) {
                message.accept(listener);
            }
        };
    }

    private static CommandSyntaxException failure(Refused refused) {
        return Nodes.failure(refused.getMessage());
    }

    private void preview(CommandContext<CommandSourceStack> context, MedicRuntime current, Area area)
            throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        Category category = Category.of(StringArgumentType.getString(context, "category"))
                .orElseThrow(() -> Nodes.failure("Choose one of " + String.join(", ", Category.words()) + "."));
        if (area.kind() == Area.Kind.CHUNK
                && !current.scans().isLoaded(area.dimension(), (int) area.x(), (int) area.z())) {
            throw Nodes.failure("That chunk isn't loaded, and Server Medic doesn't load chunks.");
        }
        Consumer<Consumer<CommandSourceStack>> later = later(source, current, Action.REMEDIATE);
        try {
            long id = current.operations().preview(operator(source, current, Action.REMEDIATE), category, area,
                    filter(context, category, current), (preview, plan) -> later.accept(listener -> {
                        if (plan != null) {
                            show(listener, plan, current);
                        } else {
                            listener.sendFailure(Component.literal("Preview " + preview.id() + " failed: "
                                    + preview.failure() + "."));
                        }
                    }));
            Chat.send(source, Chat.note("Preview " + id + " started. Nothing is removed. ")
                    .append(Chat.run("[status]", "/medic remediate")).append(" ")
                    .append(Chat.run("[cancel]", "/medic clear cancel " + id)));
        } catch (Refused e) {
            throw failure(e);
        }
        warnIfWaiting(source, current);
    }

    private static Filter filter(CommandContext<CommandSourceStack> context, Category category, MedicRuntime current)
            throws Refused {
        boolean given = context.getNodes().stream().anyMatch(node -> node.getNode().getName().equals("filters"));
        return !given ? Filter.NONE
                : Filter.parse(StringArgumentType.getString(context, "filters"), category,
                        current.config().remediation().maximumEntitiesPerOperation(),
                        id -> exists(ForgeRegistries.ENTITY_TYPES, id), id -> exists(ForgeRegistries.ITEMS, id));
    }

    private static boolean exists(IForgeRegistry<?> registry, String id) {
        ResourceLocation key = ResourceLocation.tryParse(id);
        return key != null && key.toString().equals(id) && registry.containsKey(key);
    }

    private static void warnIfWaiting(CommandSourceStack source, MedicRuntime current) {
        if (current.scheduler().mode() == WorkScheduler.Mode.PAUSED) {
            Chat.send(source, Chat.warning("The server is overloaded, so this waits until it gets better. It gives up after "
                    + current.config().diagnostics().maximumDurationSeconds() + " seconds."));
        }
    }

    private static void show(CommandSourceStack source, Plan plan, MedicRuntime current) {
        Chat.send(source, Chat.title(CleanupText.title(plan)));
        switch (plan.act()) {
            case CLEAR -> {
                CleanupText.preview(plan).forEach(line -> Chat.send(source, Chat.line(line)));
                if (plan.token() == null) {
                    return;
                }
                Chat.send(source, Chat.note("Ages only count time in which the game ran there."));
                Chat.send(source, Chat.warning("Removed things are gone for good. Have a backup."));
            }
            case UNFORCE -> {
                Chat.send(source, Chat.line(Report.Line.of("Where", plan.area().toString())));
                Chat.send(source, Chat.note("It is registered the way /forceload does it. A mod may have done that, and "
                        + "nobody can tell from here. Whatever runs there stops once the chunk unloads."));
            }
            case SAVE -> {
                Chat.send(source, Chat.warning("The server may freeze for a moment while it saves."));
                Chat.send(source, Chat.note("This is the same as /save-all. It doesn't cure lag."));
            }
        }
        confirmLine(source, plan, current);
    }

    private static void confirmLine(CommandSourceStack source, Plan plan, MedicRuntime current) {
        long left = Math.max(0, Duration.ofNanos(plan.expiresAt() - System.nanoTime()).toSeconds());
        String command = (plan.act() == Plan.Act.CLEAR ? "/medic clear confirm " : "/medic remediate confirm ")
                + plan.token();
        MutableComponent line = Chat.suggest(command, command).append(Chat.note(" within " + left + "s "));
        Chat.send(source, plan.act() == Plan.Act.CLEAR
                ? line.append(Chat.run("[cancel]", "/medic clear cancel " + plan.id())) : line);
    }

    private void confirm(CommandContext<CommandSourceStack> context, MedicRuntime current, boolean clear)
            throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        MinecraftServer server = source.getServer();
        Action action = clear ? Action.REMEDIATE : Action.CONFIGURE;
        Consumer<Consumer<CommandSourceStack>> later = later(source, current, action);
        try {
            Execution started = current.operations().confirm(operator(source, current, action),
                    StringArgumentType.getString(context, "code"), clear, ended -> {
                        later.accept(listener -> result(listener, ended));
                        announce(server, current, ended);
                    });
            Chat.send(source, Chat.note("Operation " + started.plan().id() + " confirmed. ")
                    .append(Chat.run("[status]", "/medic remediate")).append(clear
                            ? Chat.note(" ").append(Chat.run("[cancel]", "/medic clear cancel " + started.plan().id()))
                            : Chat.note("")));
        } catch (Refused e) {
            throw failure(e);
        }
        warnIfWaiting(source, current);
    }

    private static void result(CommandSourceStack source, Execution ended) {
        String text = CleanupText.result(ended);
        Chat.send(source, ended.state() == Execution.State.COMPLETED ? Chat.note(text) : Chat.warning(text));
        Report.Line left = CleanupText.leftOver(ended);
        if (left != null) {
            Chat.send(source, Chat.line(left));
        }
    }

    /** Tells everyone what happened, without saying where or by whom. */
    private static void announce(MinecraftServer server, MedicRuntime current, Execution ended) {
        if (current.config().remediation().broadcastCleanup() && ended.plan().act() == Plan.Act.CLEAR
                && ended.removed() > 0) {
            server.getPlayerList().broadcastSystemMessage(Chat.note("[Server Medic] Cleaned up "
                    + CleanupText.things(ended.plan().category(), ended.removed()) + "."), false);
        }
    }

    private static void cancel(CommandContext<CommandSourceStack> context, MedicRuntime current)
            throws CommandSyntaxException {
        long id = LongArgumentType.getLong(context, "id");
        try {
            current.operations().cancel(id);
        } catch (Refused e) {
            throw failure(e);
        }
        Chat.send(context.getSource(), Chat.note("Operation " + id + " cancelled. What was already removed stays removed."));
    }

    private void status(CommandContext<CommandSourceStack> context, MedicRuntime current) {
        CommandSourceStack source = context.getSource();
        Operations operations = current.operations();
        String blocked = operations.blocked();
        Chat.send(source, Chat.title("Cleanup"));
        Chat.send(source, Chat.line(blocked == null
                ? new Report.Line("State", "ready, by hand only", Severity.GOOD, null)
                : new Report.Line("State", "off, " + blocked, Severity.WARNING, null)));
        Chat.send(source, Chat.line(Report.Line.of("Last hour", operations.usedThisHour() + " removed of "
                + current.config().remediation().maximumEntitiesPerHour() + " allowed")));
        operations.active().ifPresent(active -> Chat.send(source,
                Chat.line(Report.Line.of("Running", CleanupText.progress(active))).append(" ")
                        .append(Chat.run("[cancel]", "/medic clear cancel " + active.plan().id()))));
        operations.last().ifPresent(last -> Chat.send(source, Chat.line(Report.Line.of("Last",
                CleanupText.result(last)))));
        String me = operator(source, current, Action.REMEDIATE).id();
        operations.preview(me).ifPresent(preview -> Chat.send(source, Chat.line(Report.Line.of("Preview",
                "number " + preview.id() + " isn't done yet"))));
        Optional<Plan> plan = operations.plan(me);
        if (plan.isPresent()) {
            show(source, plan.get(), current);
            return;
        }
        MutableComponent links = Chat.run("[recommendations]", "/medic remediate recommend").append(" ")
                .append(Chat.run("[protections]", "/medic protect list")).append(" ")
                .append(Chat.run("[limits]", "/medic limits"));
        if (nodes.allows(source, current, Action.AUDIT)) {
            links.append(" ").append(Chat.run("[history]", "/medic remediate history"));
        }
        Chat.send(source, links);
    }

    private static void recommend(CommandContext<CommandSourceStack> context, MedicRuntime current)
            throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        Scan scan = current.scans().latestResult().orElseThrow(
                () -> Nodes.failure("Nothing has been scanned yet since the server started. Run /medic diagnose first."));
        List<CleanupText.Suggestion> found = CleanupText.suggestions(scan);
        Chat.send(source, Chat.title("Worth a preview, from a scan "
                + Report.duration(Duration.between(scan.startedWall(), Instant.now())) + " ago"));
        if (found.isEmpty()) {
            Chat.send(source, Chat.note("Nothing. There aren't enough items, orbs, arrows or common monsters in one place."));
            return;
        }
        for (CleanupText.Suggestion suggestion : found.subList(0, Math.min(SHOWN, found.size()))) {
            Chat.send(source, Chat.note(suggestion.text() + " ")
                    .append(Chat.suggest("[preview]", "/medic clear preview " + suggestion.arguments())));
        }
        Chat.send(source, Chat.note("Some of it may be protected. Many entities can slow a server down, but a count "
                + "alone doesn't prove it."));
    }

    private void history(CommandContext<CommandSourceStack> context, MedicRuntime current, int number)
            throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        MinecraftServer server = source.getServer();
        Consumer<Consumer<CommandSourceStack>> later = later(source, current, Action.AUDIT);
        boolean asked = current.operations().history((number - 1) * Page.SIZE, Page.SIZE, entries -> later.accept(listener -> {
            if (entries == null) {
                listener.sendFailure(Component.literal("The audit log can't be read right now. See the server log."));
                return;
            }
            Page<Integer> page = Page.of(IntStream.range(0, entries.total()).boxed().toList(), number);
            if (page == null) {
                listener.sendFailure(Component.literal("There is no page " + number + "."));
                return;
            }
            Chat.send(listener, Chat.title("Cleanup history, newest first"));
            if (entries.shown().isEmpty()) {
                Chat.send(listener, Chat.note("Nothing recorded."));
            }
            entries.shown().forEach(entry -> Chat.send(listener,
                    Chat.line(CleanupText.entry(entry, Instant.now(), actor -> name(server, actor)))));
            Chat.pageLinks(listener, page, "/medic remediate history ");
        }));
        if (!asked) {
            throw Nodes.failure("The disk is busy. Try again in a moment.");
        }
    }

    /** The log holds only a player's ID. The name comes from what the server already knows. */
    private static String name(MinecraftServer server, String actor) {
        if (!actor.startsWith(PLAYER) || server.getProfileCache() == null) {
            return actor;
        }
        try {
            return server.getProfileCache().get(UUID.fromString(actor.substring(PLAYER.length())))
                    .map(GameProfile::getName).orElse(actor);
        } catch (IllegalArgumentException e) {
            return actor;
        }
    }

    private void unforce(CommandContext<CommandSourceStack> context, MedicRuntime current)
            throws CommandSyntaxException {
        try {
            show(context.getSource(), current.operations().planUnforce(
                    operator(context.getSource(), current, Action.CONFIGURE), chunk(context)), current);
        } catch (Refused e) {
            throw failure(e);
        }
    }

    private void save(CommandContext<CommandSourceStack> context, MedicRuntime current) throws CommandSyntaxException {
        try {
            show(context.getSource(), current.operations().planSave(
                    operator(context.getSource(), current, Action.CONFIGURE)), current);
        } catch (Refused e) {
            throw failure(e);
        }
    }

    private static void protections(CommandContext<CommandSourceStack> context, MedicRuntime current) {
        CommandSourceStack source = context.getSource();
        MedicConfig.Protection config = current.config().remediation().protection();
        List<Protection> always = new ArrayList<>(List.of(Protection.PLAYER, Protection.VILLAGER, Protection.BOSS,
                Protection.DECORATION, Protection.STORAGE, Protection.RIDING, Protection.TAMED, Protection.LEASHED,
                Protection.EQUIPPED, Protection.RARE, Protection.OWNED, Protection.MODDED, Protection.SPECIAL,
                Protection.MARKED));
        Chat.send(source, Chat.title("What cleanup never removes"));
        // The full list fills a closed chat by itself, so players get it by pointing at the line.
        Chat.send(source, Chat.line(source.isPlayer()
                ? Report.Line.of("Always", "players, villagers, bosses, pets and " + (always.size() - 4) + " more kinds",
                        String.join("\n", always.stream().map(Protection::text).toList()))
                : Report.Line.of("Always", CleanupText.reasons(always))));
        Chat.send(source, Chat.line(Report.Line.of("Anything except", Category.ENTITIES.types().size() + " vanilla types",
                String.join("\n", Category.ENTITIES.types().stream().sorted().toList()))));
        Chat.send(source, Chat.line(Report.Line.of("Named", config.protectNamed() ? "kept" : "can be removed")));
        Chat.send(source, Chat.line(Report.Line.of("Set to stay", config.protectPersistent() ? "kept" : "can be removed")));
        Chat.send(source, Chat.line(Report.Line.of("Close to a player",
                config.minimumPlayerDistanceBlocks() == 0 ? "can be removed"
                        : "kept within " + config.minimumPlayerDistanceBlocks() + " blocks")));
        Chat.send(source, Chat.line(Report.Line.of("Items and orbs", "kept for " + config.minimumItemAgeSeconds()
                + "s after they appeared")));
        List<String> listed = new ArrayList<>();
        config.protectedNamespaces().forEach(name -> listed.add(name + ":*"));
        listed.addAll(config.protectedEntityTypes());
        listed.addAll(config.protectedItemIds());
        config.protectedTags().forEach(tag -> listed.add("#" + tag));
        config.protectedZones().stream().map(Zone::toString).forEach(listed::add);
        Chat.send(source, Chat.line(Report.Line.of("From the config", listed.isEmpty() ? "nothing"
                : String.join(", ", listed.subList(0, Math.min(5, listed.size())))
                + (listed.size() > 5 ? ", " + (listed.size() - 5) + " more" : ""), String.join("\n", listed))));
        List<String> unknown = unknown(source.getServer(), config);
        if (!unknown.isEmpty()) {
            Chat.send(source, Chat.warning("Not on this server, so they protect nothing: "
                    + String.join(", ", unknown.subList(0, Math.min(5, unknown.size())))));
        }
    }

    private static List<String> unknown(MinecraftServer server, MedicConfig.Protection config) {
        List<String> unknown = new ArrayList<>();
        config.protectedEntityTypes().stream().filter(id -> !exists(ForgeRegistries.ENTITY_TYPES, id)).forEach(unknown::add);
        config.protectedItemIds().stream().filter(id -> !exists(ForgeRegistries.ITEMS, id)).forEach(unknown::add);
        for (String tag : config.protectedTags()) {
            ResourceLocation id = ResourceLocation.tryParse(tag);
            if (id == null || !ForgeRegistries.ITEMS.tags().isKnownTagName(TagKey.create(Registries.ITEM, id))
                    && !ForgeRegistries.ENTITY_TYPES.tags().isKnownTagName(TagKey.create(Registries.ENTITY_TYPE, id))) {
                unknown.add("#" + tag);
            }
        }
        List<String> dimensions = new ArrayList<>();
        server.getAllLevels().forEach(level -> dimensions.add(level.dimension().location().toString()));
        config.protectedZones().stream().filter(zone -> !dimensions.contains(zone.dimension()))
                .map(Zone::toString).forEach(unknown::add);
        return unknown;
    }

    private static void limits(CommandContext<CommandSourceStack> context, MedicRuntime current) {
        CommandSourceStack source = context.getSource();
        MedicConfig.Remediation limits = current.config().remediation();
        List<Report.Line> lines = List.of(
                Report.Line.of("Optional work", current.config().resources().optionalTickBudgetMs() + " ms per tick, now "
                        + current.scheduler().mode().reason()),
                Report.Line.of("Scans and previews", "give up after "
                        + current.config().diagnostics().maximumDurationSeconds() + "s"),
                Report.Line.of("Confirmation", "valid for " + limits.confirmationTimeoutSeconds() + "s, once"),
                Report.Line.of("Removals per tick", String.valueOf(limits.maximumEntitiesPerTick())),
                Report.Line.of("Removals per operation", String.valueOf(limits.maximumEntitiesPerOperation())),
                Report.Line.of("Removals per hour", current.operations().usedThisHour() + " of "
                        + limits.maximumEntitiesPerHour() + " used"),
                Report.Line.of("Operations at once", "1"),
                Report.Line.of("Automatic cleanup", "off, not in this version"));
        Chat.send(source, Chat.title("Limits"));
        lines.forEach(line -> Chat.send(source, Chat.line(line)));
    }

    private void stop(CommandContext<CommandSourceStack> context, MedicRuntime current) throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        try {
            current.operations().stop(operator(source, current, Action.EMERGENCY));
        } catch (Refused e) {
            throw failure(e);
        }
        source.sendSuccess(() -> Chat.warning("Emergency stop on. Nothing is removed until someone uses "
                + "/medic emergency resume, also after a restart."), true);
    }

    private void resume(CommandContext<CommandSourceStack> context, MedicRuntime current)
            throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        Consumer<Consumer<CommandSourceStack>> later = later(source, current, Action.CONFIGURE);
        try {
            current.operations().resume(operator(source, current, Action.CONFIGURE), problem -> later.accept(listener -> {
                if (problem == null) {
                    listener.sendSuccess(() -> Chat.note("Emergency stop off. Nothing that was stopped starts again."), true);
                } else {
                    listener.sendFailure(Component.literal("Not resumed: " + problem + "."));
                }
            }));
        } catch (Refused e) {
            throw failure(e);
        }
        Chat.send(source, Chat.note("Checking the audit log first."));
    }
}
