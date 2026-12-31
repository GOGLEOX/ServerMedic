package com.gogleox.servermedic.command;

import com.gogleox.servermedic.MedicRuntime;
import com.gogleox.servermedic.budget.WorkScheduler;
import com.gogleox.servermedic.diagnostic.HeldChunks;
import com.gogleox.servermedic.diagnostic.SafeSpot;
import com.gogleox.servermedic.diagnostic.Scan;
import com.gogleox.servermedic.diagnostic.Spot;
import com.gogleox.servermedic.diagnostic.Tally;
import com.gogleox.servermedic.log.EventLog;
import com.gogleox.servermedic.permission.Action;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.DimensionArgument;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

/** The commands that look into loaded chunks. */
final class DiagnoseCommands {
    /** The world border can't be further out than this. */
    private static final int MAX_CHUNK = 30_000_000 / 16;
    private static final String NOT_LOADED =
            "That chunk isn't loaded, and Server Medic doesn't load chunks to look at them.";

    /** A list in a scan's result. */
    private enum Section {
        ENTITIES("entities", "Entity types", scan -> ScanText.counts(scan.sum().entities())),
        BLOCKS("blocks", "Block entity types", scan -> ScanText.counts(scan.sum().blockEntities())),
        MODS("mods", "Entities and block entities by mod", scan -> ScanText.counts(scan.sum().namespaces())),
        CROWDED("crowded", "Chunks with the most entities", null),
        MACHINES("machines", "Chunks with the most block entities", null);

        private final String word;
        private final String title;
        private final Function<Scan, List<Report.Line>> lines;

        Section(String word, String title, Function<Scan, List<Report.Line>> lines) {
            this.word = word;
            this.title = title;
            this.lines = lines;
        }
    }

    private final Nodes nodes;

    DiagnoseCommands(Nodes nodes) {
        this.nodes = nodes;
    }

    void addTo(LiteralArgumentBuilder<CommandSourceStack> medic) {
        LiteralArgumentBuilder<CommandSourceStack> show = nodes.literal("show", Action.DIAGNOSE);
        var shownScan = nodes.argument("id", IntegerArgumentType.integer(1), Action.DIAGNOSE,
                (context, current) -> result(context.getSource(), current, find(context, current)));
        for (Section section : Section.values()) {
            shownScan.then(nodes.node(section.word, Action.DIAGNOSE,
                            (context, current) -> section(context, current, section, 1))
                    .then(nodes.argument("page", IntegerArgumentType.integer(1), Action.DIAGNOSE,
                            (context, current) -> section(context, current, section,
                                    IntegerArgumentType.getInteger(context, "page")))));
        }
        medic.then(nodes.node("diagnose", Action.DIAGNOSE,
                        (context, current) -> start(context.getSource(), current, Scan.Scope.ALL))
                .then(nodes.literal("dimension", Action.DIAGNOSE)
                        .then(nodes.argument("dimension", DimensionArgument.dimension(), Action.DIAGNOSE,
                                (context, current) -> start(context.getSource(), current,
                                        Scan.Scope.dimension(dimension(context))))))
                .then(nodes.node("status", Action.DIAGNOSE, this::latest)
                        .then(nodes.argument("id", IntegerArgumentType.integer(1), Action.DIAGNOSE,
                                (context, current) -> result(context.getSource(), current, find(context, current)))))
                .then(nodes.literal("cancel", Action.DIAGNOSE)
                        .then(nodes.argument("id", IntegerArgumentType.integer(1), Action.DIAGNOSE,
                                DiagnoseCommands::cancel)))
                .then(show.then(shownScan)));
        medic.then(nodes.node("entities", Action.VIEW, (context, current) -> entities(context, current, null))
                .then(nodes.argument("dimension", DimensionArgument.dimension(), Action.VIEW,
                        (context, current) -> entities(context, current, dimension(context)))));
        medic.then(nodes.literal("inspect", Action.DIAGNOSE).then(chunk(Action.DIAGNOSE, this::inspect)));
        medic.then(nodes.literal("teleport", Action.TELEPORT).then(chunk(Action.TELEPORT, DiagnoseCommands::teleport)));
        medic.then(nodes.literal("chunks", Action.DIAGNOSE, Action.CONFIGURE)
                .then(nodes.node("forced", Action.DIAGNOSE, this::forcedEverywhere)
                        .then(nodes.argument("dimension", DimensionArgument.dimension(), Action.DIAGNOSE,
                                        (context, current) -> forced(context, current, 1))
                                .then(nodes.argument("page", IntegerArgumentType.integer(1), Action.DIAGNOSE,
                                        (context, current) -> forced(context, current,
                                                IntegerArgumentType.getInteger(context, "page")))))));
    }

    /** The {@code diagnostic <id>} part of {@code /medic report}. */
    LiteralArgumentBuilder<CommandSourceStack> report() {
        return nodes.literal("diagnostic", Action.REPORT)
                .then(nodes.argument("id", IntegerArgumentType.integer(1), Action.REPORT,
                                (context, current) -> report(context, current, false))
                        .then(nodes.node("coordinates", Action.REPORT,
                                (context, current) -> report(context, current, true))));
    }

    private ArgumentBuilder<CommandSourceStack, ?> chunk(Action action, Nodes.Handler handler) {
        return Commands.argument("dimension", DimensionArgument.dimension())
                .then(Commands.argument("chunkX", chunkRange())
                        .then(nodes.argument("chunkZ", chunkRange(), action, handler)));
    }

    static IntegerArgumentType chunkRange() {
        return IntegerArgumentType.integer(-MAX_CHUNK, MAX_CHUNK);
    }

    static String dimension(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        return name(DimensionArgument.getDimension(context, "dimension"));
    }

    private static String name(ServerLevel level) {
        return level.dimension().location().toString();
    }

    private void start(CommandSourceStack source, MedicRuntime current, Scan.Scope scope)
            throws CommandSyntaxException {
        Scan scan = begin(source, current, scope, (listener, ended) -> result(listener, current, ended));
        Chat.send(source, Chat.note("Scan " + scan.id() + " started on " + scan.total() + " loaded chunks. ")
                .append(Chat.run("[progress]", "/medic diagnose status " + scan.id())).append(" ")
                .append(Chat.run("[cancel]", "/medic diagnose cancel " + scan.id())));
    }

    /**
     * Starts a scan and later tells whoever asked, if they are still there and still allowed. Only the
     * player's ID is held until then.
     */
    private Scan begin(CommandSourceStack source, MedicRuntime current, Scan.Scope scope, Listener onEnd)
            throws CommandSyntaxException {
        if (!current.config().diagnostics().enabled()) {
            throw Nodes.failure("Scans are turned off in the config.");
        }
        MinecraftServer server = source.getServer();
        UUID player = source.getEntity() instanceof ServerPlayer asking ? asking.getUUID() : null;
        Consumer<Scan> ended = scan -> {
            ServerPlayer online = player == null ? null : server.getPlayerList().getPlayer(player);
            if (player != null && online == null) {
                return;
            }
            CommandSourceStack listener = online == null
                    ? server.createCommandSourceStack() : online.createCommandSourceStack();
            if (nodes.stillAllows(listener, current, Action.DIAGNOSE)) {
                onEnd.tell(listener, scan);
            }
        };
        Optional<Scan> running = current.scans().running();
        if (running.isPresent()) {
            throw Nodes.failure("Scan " + running.get().id() + " is still running. Wait for it, or stop it with "
                    + "/medic diagnose cancel " + running.get().id() + ".");
        }
        Scan scan = current.scans().start(scope, current.config(), current.scheduler(), ended)
                .orElseThrow(() -> Nodes.failure("Too much work is waiting already. Try again in a moment."));
        warnIfWaiting(source, current);
        return scan;
    }

    private static void warnIfWaiting(CommandSourceStack source, MedicRuntime current) {
        if (current.scheduler().mode() == WorkScheduler.Mode.PAUSED) {
            Chat.send(source, Chat.warning("The server is overloaded, so scans wait until it gets better. They give up after "
                    + current.config().diagnostics().maximumDurationSeconds() + " seconds."));
        }
    }

    @FunctionalInterface
    private interface Listener {
        void tell(CommandSourceStack listener, Scan scan);
    }

    private void latest(CommandContext<CommandSourceStack> context, MedicRuntime current)
            throws CommandSyntaxException {
        result(context.getSource(), current, current.scans().latest()
                .orElseThrow(() -> Nodes.failure("No scan was run since the server started. Try /medic diagnose.")));
    }

    private static Scan find(CommandContext<CommandSourceStack> context, MedicRuntime current)
            throws CommandSyntaxException {
        int id = IntegerArgumentType.getInteger(context, "id");
        return current.scans().find(id).orElseThrow(
                () -> Nodes.failure("There is no scan " + id + ". Only the last few are kept."));
    }

    private void result(CommandSourceStack source, MedicRuntime current, Scan scan) {
        Chat.send(source, Chat.title(ScanText.title(scan)));
        if (!scan.state().ended()) {
            Chat.send(source, Chat.line(ScanText.state(scan)));
            Chat.send(source, Chat.line(ScanText.coverage(scan)));
            warnIfWaiting(source, current);
            Chat.send(source, Chat.run("[refresh]", "/medic diagnose status " + scan.id()).append(" ")
                    .append(Chat.run("[cancel]", "/medic diagnose cancel " + scan.id())));
            return;
        }
        ScanText.summary(scan).forEach(line -> Chat.send(source, Chat.line(line)));
        scan.entitySpots().stream().findFirst()
                .ifPresent(spot -> spot(source, current, "Fullest chunk", spot));
        if (scan.read() > 0) {
            MutableComponent links = Chat.note("Show: ");
            for (Section section : Section.values()) {
                links.append(Chat.run(section.word, "/medic diagnose show " + scan.id() + " " + section.word))
                        .append(" ");
            }
            if (nodes.allows(source, current, Action.REPORT)) {
                links.append(Chat.suggest("[save report]", "/medic report diagnostic " + scan.id()));
            }
            Chat.send(source, links);
        }
    }

    private void section(CommandContext<CommandSourceStack> context, MedicRuntime current, Section section,
                         int number) throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        Scan scan = find(context, current);
        if (!scan.state().ended()) {
            throw Nodes.failure("Scan " + scan.id() + " is still running.");
        }
        String command = "/medic diagnose show " + scan.id() + " " + section.word + " ";
        if (section.lines != null) {
            Page<Report.Line> page = page(section.lines.apply(scan), number);
            Chat.send(source, Chat.title(section.title));
            page.items().forEach(line -> Chat.send(source, Chat.line(line)));
            Chat.pageLinks(source, page, command);
            return;
        }
        Page<Spot> page = page(section == Section.CROWDED ? scan.entitySpots() : scan.blockSpots(), number);
        Chat.send(source, Chat.title(section.title));
        page.items().forEach(spot -> spot(source, current, null, spot));
        Chat.pageLinks(source, page, command);
    }

    private static <T> Page<T> page(List<T> all, int number) throws CommandSyntaxException {
        if (all.isEmpty()) {
            throw Nodes.failure("The scan found none.");
        }
        Page<T> page = Page.of(all, number);
        if (page == null) {
            throw Nodes.failure("There is no page " + number + ".");
        }
        return page;
    }

    /** One chunk with links to look closer or go there. */
    private void spot(CommandSourceStack source, MedicRuntime current, String label, Spot spot) {
        MutableComponent line = label == null ? Chat.note("") : Chat.note(label + ": ");
        String where = spot.dimension() + " " + spot.x() + " " + spot.z();
        line.append(Chat.line(ScanText.spot(spot))).append(" ")
                .append(Chat.run("[inspect]", "/medic inspect " + where));
        Chat.send(source, teleportLink(source, current, line, where));
    }

    /** Only where a chunk is, with the same links. */
    void place(CommandSourceStack source, MedicRuntime current, Spot spot) {
        String where = spot.dimension() + " " + spot.x() + " " + spot.z();
        Chat.send(source, teleportLink(source, current, Chat.line(Report.Line.of("Where", where)).append(" ")
                .append(Chat.run("[inspect]", "/medic inspect " + where)), where));
    }

    private MutableComponent teleportLink(CommandSourceStack source, MedicRuntime current, MutableComponent line,
                                          String where) {
        if (source.getEntity() instanceof ServerPlayer && current.config().diagnostics().allowTeleport()
                && nodes.allows(source, current, Action.TELEPORT)) {
            line.append(" ").append(Chat.suggest("[teleport]", "/medic teleport " + where));
        }
        return line;
    }

    private static void cancel(CommandContext<CommandSourceStack> context, MedicRuntime current)
            throws CommandSyntaxException {
        Scan scan = find(context, current);
        if (!current.scans().cancel(scan, current.scheduler())) {
            throw Nodes.failure("Scan " + scan.id() + " has already ended.");
        }
        Chat.send(context.getSource(), Chat.note("Scan " + scan.id() + " cancelled. What it read so far is kept."));
    }

    /** @param dimension null for all of them */
    private void entities(CommandContext<CommandSourceStack> context, MedicRuntime current, String dimension)
            throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        Scan scan = current.scans().latestCovering(dimension).orElse(null);
        if (scan == null) {
            Chat.send(source, Chat.note("Nothing has been scanned yet since the server started. ")
                    .append(nodes.allows(source, current, Action.DIAGNOSE)
                            ? Chat.run("[scan now]", dimension == null
                                    ? "/medic diagnose" : "/medic diagnose dimension " + dimension)
                            : Chat.note("Someone who may use /medic diagnose can do that.")));
            return;
        }
        Tally tally = dimension == null ? scan.sum() : scan.dimensions().getOrDefault(dimension, new Tally());
        Chat.send(source, Chat.title("Entities in " + (dimension == null ? ScanText.scope(scan) : dimension)
                + ", scanned " + Report.duration(Duration.between(scan.startedWall(), Instant.now())) + " ago"));
        if (scan.state() != Scan.State.COMPLETE) {
            Chat.send(source, Chat.warning("The scan wasn't complete, " + scan.reason() + "."));
        }
        if (tally.entityTotal() == 0) {
            Chat.send(source, Chat.note("None found."));
        }
        ScanText.counts(tally.entities()).stream().limit(Page.SIZE)
                .forEach(line -> Chat.send(source, Chat.line(line)));
        int more = tally.entities().size() - Page.SIZE;
        if (more > 0) {
            Chat.send(source, Chat.note(ScanText.moreTypes(more) + ". ").append(nodes.allows(source, current, Action.DIAGNOSE)
                    ? Chat.run("[all types]", "/medic diagnose show " + scan.id() + " entities") : Chat.note("")));
        }
    }

    private void inspect(CommandContext<CommandSourceStack> context, MedicRuntime current)
            throws CommandSyntaxException {
        ServerLevel level = DimensionArgument.getDimension(context, "dimension");
        int x = IntegerArgumentType.getInteger(context, "chunkX");
        int z = IntegerArgumentType.getInteger(context, "chunkZ");
        String dimension = name(level);
        if (!current.scans().isLoaded(dimension, x, z)) {
            throw Nodes.failure(NOT_LOADED);
        }
        boolean forced = level.getForcedChunks().contains(ChunkPos.asLong(x, z));
        begin(context.getSource(), current, Scan.Scope.chunk(dimension, x, z), (listener, scan) -> {
            Chat.send(listener, Chat.title("Chunk " + x + " " + z + " in " + dimension));
            if (scan.read() == 0) {
                Chat.send(listener, Chat.warning("It could not be read, " + scan.reason() + "."));
                return;
            }
            ScanText.chunk(scan, forced).forEach(line -> Chat.send(listener, Chat.line(line)));
            MutableComponent where = Chat.note("Blocks " + x * 16 + " " + z * 16 + " to " + (x * 16 + 15) + " "
                    + (z * 16 + 15));
            Chat.send(listener, teleportLink(listener, current, where, dimension + " " + x + " " + z));
        });
    }

    private static void teleport(CommandContext<CommandSourceStack> context, MedicRuntime current)
            throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        ServerLevel level = DimensionArgument.getDimension(context, "dimension");
        int x = IntegerArgumentType.getInteger(context, "chunkX");
        int z = IntegerArgumentType.getInteger(context, "chunkZ");
        if (!current.config().diagnostics().allowTeleport()) {
            throw Nodes.failure("Teleporting is turned off in the config.");
        }
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            throw Nodes.failure("Only a player can teleport. The chunk starts at block " + x * 16 + " " + z * 16 + ".");
        }
        if (level.getChunkSource().getChunkNow(x, z) == null) {
            throw Nodes.failure(NOT_LOADED);
        }
        Vec3 place = SafeSpot.find(level, x, z, player)
                .orElseThrow(() -> Nodes.failure("There is no safe place to stand in that chunk."));
        player.teleportTo(level, place.x, place.y, place.z, player.getYRot(), player.getXRot());
        if (player.serverLevel() != level) {
            throw Nodes.failure("Another mod stopped the teleport.");
        }
        EventLog.info("teleport", "dimension", name(level), "chunk", x + " " + z);
        Chat.send(source, Chat.note("Moved to chunk " + x + " " + z + " in " + name(level) + "."));
    }

    private void forcedEverywhere(CommandContext<CommandSourceStack> context, MedicRuntime current) {
        CommandSourceStack source = context.getSource();
        Chat.send(source, Chat.title("Chunks kept loaded on purpose"));
        for (ServerLevel level : source.getServer().getAllLevels()) {
            HeldChunks held = HeldChunks.of(level);
            MutableComponent line = Chat.line(Report.Line.of(name(level), held.byCommand().size() + " with /forceload, "
                            + held.byBlocks().size() + " by mod blocks, " + held.byEntities().size() + " by mod entities",
                    "Only what is registered with the game or Forge. Mods can keep chunks loaded in other ways, "
                            + "and Forge doesn't say which mod a registration belongs to."));
            Chat.send(source, held.total() == 0
                    ? line : line.append(" ").append(Chat.run("[list]", "/medic chunks forced " + name(level))));
        }
    }

    private static void forced(CommandContext<CommandSourceStack> context, MedicRuntime current, int number)
            throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        ServerLevel level = DimensionArgument.getDimension(context, "dimension");
        HeldChunks held = HeldChunks.of(level);
        List<Report.Line> lines = new ArrayList<>();
        held.byCommand().forEach(chunk -> lines.add(Report.Line.of(chunk.x + " " + chunk.z, "/forceload")));
        held.byBlocks().forEach(chunk -> lines.add(Report.Line.of(chunk.x + " " + chunk.z, "a mod's block")));
        held.byEntities().forEach(chunk -> lines.add(Report.Line.of(chunk.x + " " + chunk.z, "a mod's entity")));
        Page<Report.Line> page = Page.of(lines, number);
        if (page == null) {
            throw Nodes.failure("There is no page " + number + ".");
        }
        Chat.send(source, Chat.title("Kept loaded in " + name(level)));
        if (lines.isEmpty()) {
            Chat.send(source, Chat.note("None registered."));
        }
        for (Report.Line line : page.items()) {
            Chat.send(source, Chat.line(line).append(" ")
                    .append(Chat.run("[inspect]", "/medic inspect " + name(level) + " " + line.label())));
        }
        Chat.pageLinks(source, page, "/medic chunks forced " + name(level) + " ");
    }

    private static void report(CommandContext<CommandSourceStack> context, MedicRuntime current, boolean coordinates)
            throws CommandSyntaxException {
        Scan scan = find(context, current);
        if (!scan.state().ended()) {
            throw Nodes.failure("Scan " + scan.id() + " is still running.");
        }
        ReportSaver.save(context.getSource(), current,
                Export.scan(current, scan, coordinates, ReportSaver.platform(), Instant.now()));
    }
}
