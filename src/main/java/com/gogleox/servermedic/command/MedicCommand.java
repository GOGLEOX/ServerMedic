package com.gogleox.servermedic.command;

import com.gogleox.servermedic.MedicRuntime;
import com.gogleox.servermedic.config.ConfigResult;
import com.gogleox.servermedic.config.MedicConfig;
import com.gogleox.servermedic.incident.Incident;
import com.gogleox.servermedic.incident.Incidents;
import com.gogleox.servermedic.incident.Preference;
import com.gogleox.servermedic.incident.Severity;
import com.gogleox.servermedic.monitor.WorldReading;
import com.gogleox.servermedic.permission.Action;
import com.gogleox.servermedic.permission.Gatekeeper;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import net.minecraft.SharedConstants;
import net.minecraft.Util;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.versions.forge.ForgeVersion;

import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/** The {@code /medic} command. */
public final class MedicCommand {
    private static final int DEFAULT_HISTORY_MINUTES = 15;
    private static final int MAX_ERRORS_SHOWN = 5;

    private record Entry(String command, String description, Action action) {
    }

    private static final List<Entry> COMMANDS = List.of(
            new Entry("/medic", "server health", Action.VIEW),
            new Entry("/medic history", "trend over 1m, 5m, 15m or 60m", Action.VIEW),
            new Entry("/medic dimensions", "loaded chunks and entities per dimension", Action.VIEW),
            new Entry("/medic incidents", "past and current trouble", Action.VIEW),
            new Entry("/medic alerts", "your alert settings", Action.ALERTS),
            new Entry("/medic report", "save a report you can share", Action.REPORT),
            new Entry("/medic live", "turn the display above your hotbar on or off", Action.VIEW),
            new Entry("/medic overhead", "what Server Medic itself costs", Action.VIEW),
            new Entry("/medic reload", "read the config file again", Action.CONFIGURE),
            new Entry("/medic help", "this list", Action.VIEW));

    private final Supplier<MedicRuntime> runtime;
    private final Gatekeeper gatekeeper;
    private final LiveView live;

    /** @param runtime returns null while no server is running */
    public MedicCommand(Supplier<MedicRuntime> runtime, Gatekeeper gatekeeper, LiveView live) {
        this.runtime = runtime;
        this.gatekeeper = gatekeeper;
        this.live = live;
    }

    public void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        LiteralArgumentBuilder<CommandSourceStack> history = node("history", Action.VIEW,
                (context, current) -> history(context.getSource(), current, DEFAULT_HISTORY_MINUTES));
        for (int minutes : new int[] {1, 5, 15, 60}) {
            history.then(node(minutes + "m", Action.VIEW,
                    (context, current) -> history(context.getSource(), current, minutes)));
        }
        dispatcher.register(node("medic", Action.VIEW, this::overview)
                .then(node("help", Action.VIEW, this::help))
                .then(history)
                .then(node("dimensions", Action.VIEW, (context, current) -> dimensions(context, current, 1))
                        .then(Commands.argument("page", IntegerArgumentType.integer(1))
                                .executes(guarded(Action.VIEW, (context, current) -> dimensions(
                                        context, current, IntegerArgumentType.getInteger(context, "page"))))))
                .then(node("live", Action.VIEW, (context, current) -> live(context, null))
                        .then(node("on", Action.VIEW, (context, current) -> live(context, true)))
                        .then(node("off", Action.VIEW, (context, current) -> live(context, false))))
                .then(node("incidents", Action.VIEW, (context, current) -> incidents(context, current, 1))
                        .then(Commands.argument("page", IntegerArgumentType.integer(1))
                                .executes(guarded(Action.VIEW, (context, current) -> incidents(
                                        context, current, IntegerArgumentType.getInteger(context, "page"))))))
                .then(literal("incident", Action.VIEW).then(incidentId(Action.VIEW, this::incident)))
                .then(node("alerts", Action.ALERTS, (context, current) -> alerts(context, current, null))
                        .then(node("on", Action.ALERTS, (context, current) ->
                                alerts(context, current, p -> p.withSubscribed(true))))
                        .then(node("off", Action.ALERTS, (context, current) ->
                                alerts(context, current, p -> p.withSubscribed(false))))
                        .then(literal("severity", Action.ALERTS)
                                .then(node("warning", Action.ALERTS, (context, current) ->
                                        alerts(context, current, p -> p.withMinimum(Severity.WARNING))))
                                .then(node("critical", Action.ALERTS, (context, current) ->
                                        alerts(context, current, p -> p.withMinimum(Severity.CRITICAL)))))
                        .then(literal("ack", Action.ALERTS)
                                .then(node("all", Action.ALERTS, MedicCommand::acknowledgeAll))
                                .then(incidentId(Action.ALERTS, MedicCommand::acknowledge))))
                .then(node("report", Action.REPORT, this::healthReport)
                        .then(literal("incident", Action.REPORT).then(incidentId(Action.REPORT,
                                (context, current) -> loadOne(context, current, Action.REPORT, incident ->
                                        report(context.getSource(), current, Export.incident(
                                                current, incident, platform(), Instant.now())))))))
                .then(node("overhead", Action.VIEW, this::overhead))
                .then(node("reload", Action.CONFIGURE, this::reload)));
    }

    private LiteralArgumentBuilder<CommandSourceStack> node(String name, Action action, Handler handler) {
        return literal(name, action).executes(guarded(action, handler));
    }

    private LiteralArgumentBuilder<CommandSourceStack> literal(String name, Action action) {
        return Commands.literal(name).requires(visibleWith(action));
    }

    private RequiredArgumentBuilder<CommandSourceStack, Long> incidentId(Action action, Handler handler) {
        return Commands.argument("id", LongArgumentType.longArg(1)).executes(guarded(action, handler));
    }

    /**
     * Hides the command from anyone who may not use it. Datapack functions are parsed before the
     * server starts, when there is no config to check against, so everything passes at that point.
     */
    private Predicate<CommandSourceStack> visibleWith(Action action) {
        return source -> {
            MedicRuntime current = runtime.get();
            return current == null || gatekeeper.allows(source, current, action);
        };
    }

    /** Checks again on every run, because functions skip the check above once they are loaded. */
    private Command<CommandSourceStack> guarded(Action action, Handler handler) {
        return context -> {
            MedicRuntime current = runtime.get();
            if (current == null || !gatekeeper.allows(context.getSource(), current, action)) {
                throw failure("You don't have permission to do that.");
            }
            handler.run(context, current);
            return Command.SINGLE_SUCCESS;
        };
    }

    private void overview(CommandContext<CommandSourceStack> context, MedicRuntime current) {
        CommandSourceStack source = context.getSource();
        MinecraftServer server = source.getServer();
        MutableComponent title = Chat.title("Server Medic " + current.version());
        for (Incident incident : current.incidents().open()) {
            title.append(" ").append(Chat.run("[incident " + incident.id() + " open]",
                    "/medic incident " + incident.id()));
        }
        Chat.send(source, title);
        Report.health(current.monitor(), System.nanoTime(), current.config(),
                        Runtime.getRuntime().availableProcessors())
                .forEach(line -> Chat.send(source, Chat.line(line)));
        Chat.send(source, Chat.line(Report.Line.of("Players", server.getPlayerCount() + " of "
                + server.getMaxPlayers() + ", server up " + Report.duration(current.uptime()))));
        if (!current.configValid()) {
            Chat.send(source, Chat.error("Config: rejected, running on safe defaults. See the server log."));
        }
        Chat.send(source, Chat.note("More: ")
                .append(Chat.run("/medic history", "/medic history")).append(Chat.note(", "))
                .append(Chat.run("/medic incidents", "/medic incidents")).append(Chat.note(", "))
                .append(Chat.run("/medic help", "/medic help")));
    }

    private void help(CommandContext<CommandSourceStack> context, MedicRuntime current) {
        CommandSourceStack source = context.getSource();
        Chat.send(source, Chat.title("Server Medic commands"));
        for (Entry entry : COMMANDS) {
            if (gatekeeper.allows(source, current, entry.action())) {
                MutableComponent command = entry.action().sensitive()
                        ? Chat.suggest(entry.command(), entry.command())
                        : Chat.run(entry.command(), entry.command());
                Chat.send(source, command.append(Chat.note(" - " + entry.description())));
            }
        }
    }

    private static void history(CommandSourceStack source, MedicRuntime current, int minutes) {
        Chat.send(source, Chat.title("Last " + minutes + (minutes == 1 ? " minute" : " minutes")));
        Report.history(current.monitor(), System.nanoTime(), minutes, current.config())
                .forEach(line -> Chat.send(source, Chat.line(line)));
        MutableComponent others = Chat.note("Show: ");
        for (String length : List.of("1m", "5m", "15m", "60m")) {
            others.append(Chat.run(length, "/medic history " + length)).append(" ");
        }
        Chat.send(source, others);
    }

    private static void dimensions(CommandContext<CommandSourceStack> context, MedicRuntime current, int number)
            throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        if (!current.config().monitoring().dimensionStatistics()) {
            throw failure("Dimension counts are turned off in the config.");
        }
        WorldReading world = current.monitor().world().orElse(null);
        if (world == null) {
            throw failure("Dimension counts aren't available yet. Try again in a few seconds.");
        }
        Page<Report.Line> page = Page.of(Report.dimensions(world), number);
        if (page == null) {
            throw failure("There is no page " + number + ".");
        }
        Chat.send(source, Chat.title("Dimensions, counted "
                + Report.duration(current.monitor().worldAge(System.nanoTime())) + " ago"));
        page.items().forEach(line -> Chat.send(source, Chat.line(line)));
        pageLinks(source, page, "/medic dimensions ");
    }

    private static void pageLinks(CommandSourceStack source, Page<?> page, String command) {
        if (page.total() > 1) {
            MutableComponent footer = Chat.note("Page " + page.number() + " of " + page.total());
            if (page.number() > 1) {
                footer.append(" ").append(Chat.run("[previous]", command + (page.number() - 1)));
            }
            if (page.number() < page.total()) {
                footer.append(" ").append(Chat.run("[next]", command + (page.number() + 1)));
            }
            Chat.send(source, footer);
        }
    }

    private void incidents(CommandContext<CommandSourceStack> context, MedicRuntime current, int number)
            throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        Page<Long> page = Page.of(current.incidents().ids(), number);
        if (page == null) {
            throw failure("There is no page " + number + ".");
        }
        load(source, current, Action.VIEW, page.items(), incidents -> {
            Chat.send(source, Chat.title("Incidents, newest first"));
            if (!current.config().incidents().enabled()) {
                Chat.send(source, Chat.note("New incidents aren't recorded, that's turned off in the config."));
            } else if (incidents.isEmpty()) {
                Chat.send(source, Chat.note("None recorded."));
            }
            Instant now = Instant.now();
            for (Incident incident : incidents) {
                Report.Line row = IncidentText.row(incident, now);
                Chat.send(source, Chat.run(row.label(), "/medic incident " + incident.id())
                        .append(" ").append(Chat.value(row)));
            }
            if (current.incidents().historyDamaged()) {
                Chat.send(source, Chat.warning("Part of the history could not be read. See the server log."));
            }
            pageLinks(source, page, "/medic incidents ");
        });
    }

    /**
     * Gets incidents and continues with them. Older ones are read from disk first, which takes a moment,
     * so permission is checked again after that.
     */
    private void load(CommandSourceStack source, MedicRuntime current, Action action, List<Long> ids,
                      Consumer<List<Incident>> then) {
        boolean[] later = {false};
        current.incidents().load(ids, source.getServer(), incidents -> {
            if (later[0] && (runtime.get() != current || !gatekeeper.allows(source, current, action))) {
                return;
            }
            if (incidents == null) {
                source.sendFailure(Component.literal("The incident history can't be read right now. "
                        + "See the server log."));
            } else {
                then.accept(incidents);
            }
        });
        later[0] = true;
    }

    private void loadOne(CommandContext<CommandSourceStack> context, MedicRuntime current, Action action,
                         Consumer<Incident> then) throws CommandSyntaxException {
        long id = knownId(context, current);
        load(context.getSource(), current, action, List.of(id), found -> {
            if (found.isEmpty()) {
                context.getSource().sendFailure(Component.literal("Incident " + id + " can't be read."));
            } else {
                then.accept(found.get(0));
            }
        });
    }

    private static long knownId(CommandContext<CommandSourceStack> context, MedicRuntime current)
            throws CommandSyntaxException {
        long id = LongArgumentType.getLong(context, "id");
        if (!current.incidents().has(id)) {
            throw failure("There is no incident " + id + ", or it is no longer kept.");
        }
        return id;
    }

    private void incident(CommandContext<CommandSourceStack> context, MedicRuntime current)
            throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        loadOne(context, current, Action.VIEW, incident -> showIncident(source, current, incident));
    }

    private void showIncident(CommandSourceStack source, MedicRuntime current, Incident incident) {
        Chat.send(source, Chat.title("Incident " + incident.id() + ", " + incident.kind().label()));
        IncidentText.details(incident).forEach(line -> Chat.send(source, Chat.line(line)));
        MutableComponent links = Chat.note("");
        if (source.getEntity() instanceof ServerPlayer player && gatekeeper.allows(source, current, Action.ALERTS)) {
            links.append(current.incidents().preference(player.getUUID()).hasRead(incident.id())
                    ? Chat.note("Acknowledged ")
                    : Chat.run("[acknowledge]", "/medic alerts ack " + incident.id()).append(" "));
        }
        if (gatekeeper.allows(source, current, Action.REPORT)) {
            links.append(Chat.suggest("[save report]", "/medic report incident " + incident.id())).append(" ");
        }
        Chat.send(source, links.append(Chat.run("[all incidents]", "/medic incidents")));
    }

    /** @param change null to only show the settings */
    private static void alerts(CommandContext<CommandSourceStack> context, MedicRuntime current,
                               UnaryOperator<Preference> change) throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        ServerPlayer player = alertPlayer(source);
        Incidents incidents = current.incidents();
        if (change != null) {
            incidents.setPreference(player.getUUID(), change.apply(incidents.preference(player.getUUID())));
        }
        Preference preference = incidents.preference(player.getUUID());
        Chat.send(source, Chat.title("Your alerts"));
        Chat.send(source, Chat.line(Report.Line.of("Alerts", preference.subscribed() ? "on" : "off")).append(" ")
                .append(preference.subscribed()
                        ? Chat.run("[turn off]", "/medic alerts off")
                        : Chat.run("[turn on]", "/medic alerts on")));
        boolean criticalOnly = preference.minimum() == Severity.CRITICAL;
        Chat.send(source, Chat.line(Report.Line.of("Severity", criticalOnly ? "critical only" : "warning and critical"))
                .append(" ")
                .append(criticalOnly
                        ? Chat.run("[include warnings]", "/medic alerts severity warning")
                        : Chat.run("[critical only]", "/medic alerts severity critical")));
        if (!current.config().alerts().enabled()) {
            Chat.send(source, Chat.warning("Alerts are turned off for everyone in the config."));
        }
    }

    private static ServerPlayer alertPlayer(CommandSourceStack source) throws CommandSyntaxException {
        if (source.getEntity() instanceof ServerPlayer player) {
            return player;
        }
        throw failure("Alert settings belong to a player. The console gets every alert in the server log.");
    }

    private static void acknowledge(CommandContext<CommandSourceStack> context, MedicRuntime current)
            throws CommandSyntaxException {
        ServerPlayer player = alertPlayer(context.getSource());
        long id = knownId(context, current);
        current.incidents().acknowledge(player.getUUID(), id);
        Chat.send(context.getSource(), Chat.note("Incident " + id + " acknowledged."
                + (current.incidents().open().stream().anyMatch(incident -> incident.id() == id) ? " You'll only hear about it again if it gets worse." : "")));
    }

    private static void acknowledgeAll(CommandContext<CommandSourceStack> context, MedicRuntime current)
            throws CommandSyntaxException {
        current.incidents().acknowledgeAll(alertPlayer(context.getSource()).getUUID());
        Chat.send(context.getSource(), Chat.note("All incidents acknowledged."));
    }

    private void healthReport(CommandContext<CommandSourceStack> context, MedicRuntime current) {
        List<Long> ids = current.incidents().ids();
        load(context.getSource(), current, Action.REPORT, ids.subList(0, Math.min(Export.MAX_INCIDENTS, ids.size())),
                incidents -> report(context.getSource(), current, Export.health(
                        current, incidents, platform(), System.nanoTime(), Instant.now())));
    }

    private static void report(CommandSourceStack source, MedicRuntime current, Export export) {
        boolean started = current.writeReport(export.text(), export.json(), source.getServer(), (name, problem) -> {
            if (name == null) {
                source.sendFailure(Component.literal("Report not saved: " + problem));
            } else {
                Chat.send(source, Chat.note("Saved as " + name + ".txt and .json in the world folder under "
                        + "servermedic/reports."));
            }
        });
        if (!started) {
            source.sendFailure(Component.literal("Another report is still being saved. Try again in a moment."));
            return;
        }
        Chat.send(source, Chat.note("Saving the report. Its name is also written to the server log."));
    }

    private static String platform() {
        return "Minecraft " + SharedConstants.getCurrentVersion().getName() + ", Forge " + ForgeVersion.getVersion()
                + ", Java " + Runtime.version().feature();
    }

    /** @param wanted null to switch to the opposite of what it is now */
    private void live(CommandContext<CommandSourceStack> context, Boolean wanted) throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            throw failure("Only a player can use the live display. Try /medic instead.");
        }
        boolean on = wanted == null ? !live.isOn(player) : wanted;
        live.set(player, on);
        Chat.send(source, Chat.note(on
                ? "Live display on. It stops when you leave the server."
                : "Live display off."));
    }

    private void overhead(CommandContext<CommandSourceStack> context, MedicRuntime current) {
        CommandSourceStack source = context.getSource();
        Chat.send(source, Chat.title("Server Medic overhead"));
        Report.overhead(current.monitor(), current.scheduler(), current.failures(), System.nanoTime(),
                        current.config().resources(), current.incidents().storageProblem())
                .forEach(line -> Chat.send(source, Chat.line(line)));
    }

    private void reload(CommandContext<CommandSourceStack> context, MedicRuntime current)
            throws CommandSyntaxException {
        CommandSourceStack source = context.getSource();
        MinecraftServer server = source.getServer();
        MedicConfig before = current.config();
        boolean started = current.reload(Util.ioPool(), server,
                () -> gatekeeper.allows(source, current, Action.CONFIGURE),
                result -> reloaded(source, server, current, before, result));
        if (!started) {
            throw failure("A reload is already running.");
        }
        // The result comes a moment later, too late for RCON, which only hears replies sent right away.
        Chat.send(source, Chat.note("Reading the config. The result is also written to the server log."));
    }

    private static void reloaded(CommandSourceStack source, MinecraftServer server, MedicRuntime current,
                                 MedicConfig before, ConfigResult result) {
        if (result.config().isEmpty()) {
            source.sendFailure(Component.literal("Config not reloaded. The old settings are still in use."));
            result.errors().stream().limit(MAX_ERRORS_SHOWN)
                    .forEach(error -> source.sendFailure(Component.literal("- " + error)));
            if (result.errors().size() > MAX_ERRORS_SHOWN) {
                source.sendFailure(Component.literal("- and more, listed in the server log"));
            }
            return;
        }
        // Permission levels may have changed, and clients only show commands they were told about.
        server.getPlayerList().getPlayers().forEach(server.getCommands()::sendCommands);
        source.sendSuccess(() -> Component.literal("Server Medic config reloaded."), true);
        if (!before.monitoring().equals(current.config().monitoring())) {
            Chat.send(source, Chat.note("Monitoring settings changed, so the history starts over."));
        }
        result.warnings().forEach(warning -> Chat.send(source, Chat.note("Note: " + warning)));
    }

    private static CommandSyntaxException failure(String message) {
        return new SimpleCommandExceptionType(Component.literal(message)).create();
    }

    @FunctionalInterface
    private interface Handler {
        void run(CommandContext<CommandSourceStack> context, MedicRuntime current) throws CommandSyntaxException;
    }
}
