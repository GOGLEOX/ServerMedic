package com.gogleox.servermedic.command;

import com.gogleox.servermedic.MedicRuntime;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraftforge.versions.forge.ForgeVersion;

/** Saves reports and says how that went. */
final class ReportSaver {
    private ReportSaver() {
    }

    static void save(CommandSourceStack source, MedicRuntime current, Export export) {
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

    /** The versions a report should name. */
    static String platform() {
        return "Minecraft " + SharedConstants.getCurrentVersion().getName() + ", Forge " + ForgeVersion.getVersion()
                + ", Java " + Runtime.version().feature();
    }
}
