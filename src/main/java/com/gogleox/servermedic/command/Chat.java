package com.gogleox.servermedic.command;

import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;

/**
 * Builds chat text. Everything is literal, because clients don't have the mod and so couldn't look up
 * translations. Colors only repeat what the words say, since the console doesn't show them.
 */
final class Chat {
    private Chat() {
    }

    static void send(CommandSourceStack source, Component line) {
        source.sendSuccess(() -> line, false);
    }

    static MutableComponent title(String text) {
        return Component.literal(text).withStyle(ChatFormatting.GOLD);
    }

    static MutableComponent note(String text) {
        return Component.literal(text).withStyle(ChatFormatting.GRAY);
    }

    static MutableComponent warning(String text) {
        return Component.literal(text).withStyle(ChatFormatting.YELLOW);
    }

    static MutableComponent error(String text) {
        return Component.literal(text).withStyle(ChatFormatting.RED);
    }

    static MutableComponent line(Report.Line line) {
        MutableComponent text = note(line.label() + ": ").append(value(line));
        return line.hint() == null ? text : text.withStyle(style -> style.withHoverEvent(hover(line.hint())));
    }

    static MutableComponent value(Report.Line line) {
        return Component.literal(line.value()).withStyle(switch (line.severity()) {
            case NONE -> ChatFormatting.WHITE;
            case GOOD -> ChatFormatting.GREEN;
            case WARNING -> ChatFormatting.YELLOW;
            case CRITICAL -> ChatFormatting.RED;
        });
    }

    /** Text that runs a read-only command when clicked. */
    static MutableComponent run(String text, String command) {
        return link(text, ClickEvent.Action.RUN_COMMAND, command, "Click to run " + command);
    }

    /** Text that puts a command in the chat box, for anything that changes something. */
    static MutableComponent suggest(String text, String command) {
        return link(text, ClickEvent.Action.SUGGEST_COMMAND, command, "Click to type " + command);
    }

    /** @param command what to run for another page, up to the number */
    static void pageLinks(CommandSourceStack source, Page<?> page, String command) {
        if (page.total() > 1) {
            MutableComponent footer = note("Page " + page.number() + " of " + page.total());
            if (page.number() > 1) {
                footer.append(" ").append(run("[previous]", command + (page.number() - 1)));
            }
            if (page.number() < page.total()) {
                footer.append(" ").append(run("[next]", command + (page.number() + 1)));
            }
            send(source, footer);
        }
    }

    private static MutableComponent link(String text, ClickEvent.Action action, String command, String hint) {
        return Component.literal(text).withStyle(style -> style
                .withColor(ChatFormatting.AQUA)
                .withClickEvent(new ClickEvent(action, command))
                .withHoverEvent(hover(hint)));
    }

    private static HoverEvent hover(String text) {
        return new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(text));
    }
}
