package com.gogleox.servermedic.command;

import com.gogleox.servermedic.MedicRuntime;
import com.gogleox.servermedic.integration.Spark;
import com.gogleox.servermedic.intelligence.Analysis;
import com.gogleox.servermedic.intelligence.Finding;
import com.gogleox.servermedic.permission.Action;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.MutableComponent;

import java.time.Instant;
import java.util.List;
import java.util.Locale;

/** The commands that explain what stands out and point to a profiler. */
final class FindingCommands {
    /** With the lines around them, this many fit in the closed chat. */
    private static final int SHOWN = 6;

    private final Nodes nodes;
    private final DiagnoseCommands diagnose;

    FindingCommands(Nodes nodes, DiagnoseCommands diagnose) {
        this.nodes = nodes;
        this.diagnose = diagnose;
    }

    void addTo(LiteralArgumentBuilder<CommandSourceStack> medic) {
        LiteralArgumentBuilder<CommandSourceStack> findings =
                nodes.node("findings", Action.DIAGNOSE, FindingCommands::list);
        for (Finding.Kind kind : Finding.Kind.values()) {
            findings.then(nodes.node(kind.word(), Action.DIAGNOSE,
                    (context, current) -> details(context.getSource(), current, kind)));
        }
        medic.then(findings);
        medic.then(nodes.node("profiler", Action.DIAGNOSE, FindingCommands::profiler));
    }

    private static void list(CommandContext<CommandSourceStack> context, MedicRuntime current) {
        CommandSourceStack source = context.getSource();
        Analysis.Result result = current.analyze(System.nanoTime(), Instant.now());
        Chat.send(source, Chat.title("What stands out"));
        Chat.send(source, Chat.note(result.basis()));
        if (result.findings().isEmpty()) {
            Chat.send(source, Chat.note("Nothing unusual."));
        }
        result.findings().stream().limit(SHOWN).forEach(finding -> Chat.send(source,
                Chat.value(new Report.Line("", finding.summary(), finding.severity(), null)).append(" ")
                        .append(Chat.run("[details]", "/medic findings " + finding.kind().word()))));
        int more = result.findings().size() - SHOWN;
        if (more > 0) {
            MutableComponent rest = Chat.note("Also: ");
            result.findings().stream().skip(SHOWN).forEach(finding -> rest.append(Chat.run(finding.kind().word(),
                    "/medic findings " + finding.kind().word())).append(" "));
            Chat.send(source, rest);
        }
    }

    private void details(CommandSourceStack source, MedicRuntime current, Finding.Kind kind)
            throws CommandSyntaxException {
        Finding finding = current.analyze(System.nanoTime(), Instant.now()).findings().stream()
                .filter(found -> found.kind() == kind).findFirst()
                .orElseThrow(() -> Nodes.failure("That doesn't stand out right now. See /medic findings."));
        Chat.send(source, Chat.title(finding.summary()));
        lines(finding).forEach(line -> Chat.send(source, Chat.line(line)));
        if (finding.place() != null) {
            diagnose.place(source, current, finding.place());
        }
        Chat.send(source, Chat.run("[all findings]", "/medic findings").append(" ")
                .append(Chat.run("[profiler]", "/medic profiler")));
    }

    static List<Report.Line> lines(Finding finding) {
        return List.of(
                Report.Line.of("Measured", finding.measured()),
                Report.Line.of("Confidence", finding.confidence().name().toLowerCase(Locale.ROOT)
                        + switch (finding.confidence()) {
                            case HIGH -> ", clearly different from normal";
                            case MODERATE -> ", measured but without a fair comparison";
                            case LOW -> ", old or incomplete data";
                        }, "How sure it is that this is unusual, not that it causes lag."),
                Report.Line.of("Meaning", finding.meaning()),
                Report.Line.of("Next", finding.advice()),
                Report.Line.of("Note", finding.limits()));
    }

    private static void profiler(CommandContext<CommandSourceStack> context, MedicRuntime current) {
        CommandSourceStack source = context.getSource();
        Spark.Found spark = Spark.find(source);
        Chat.send(source, Chat.title("Profiler"));
        Chat.send(source, Chat.note("It shows what takes the time, which Server Medic can't."));
        switch (spark.state()) {
            case ABSENT -> Chat.send(source, Chat.note("spark isn't installed. It is a separate mod, and Server Medic "
                    + "works without it."));
            case NO_COMMAND -> Chat.send(source, Chat.warning("spark " + spark.version()
                    + " is installed, but its command isn't available."));
            case UNTESTED -> {
                Chat.send(source, Chat.note("spark " + spark.version() + " is installed. Server Medic was only tried with "
                        + Spark.TESTED + ", so look up its commands first: ")
                        .append(Chat.suggest("/spark help", "/spark help")));
                privacy(source);
            }
            case READY -> {
                command(source, "/spark tps", "tick times and processor load");
                command(source, "/spark profiler start --timeout 60 --save-to-file", "saved on the server");
                command(source, "/spark profiler start --timeout 60", "uploaded");
                privacy(source);
            }
        }
    }

    private static void command(CommandSourceStack source, String command, String description) {
        Chat.send(source, Chat.suggest(command, command).append(Chat.note(" - " + description)));
    }

    private static void privacy(CommandSourceStack source) {
        Chat.send(source, Chat.warning("Without --save-to-file, spark uploads the profile to its website, where anyone "
                + "with the link can see it.").append(Chat.note(" spark has its own permissions.")));
    }
}
