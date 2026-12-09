package com.minesystem.chat;

import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;

/** No card content, private id, or sender-provided command can enter a clickable command. */
public final class CardShareLink {
    public static final String COMMAND_ROOT = "minesystemcard";
    private CardShareLink() { }

    public static String command(UUID token) {
        return "/" + COMMAND_ROOT + " receive " + java.util.Objects.requireNonNull(token);
    }

    /** Accept only the exact command emitted by our link, not prefixes or extra arguments. */
    public static UUID tokenFromCommand(String command) {
        String prefix = "/" + COMMAND_ROOT + " receive ";
        if (command == null || !command.startsWith(prefix)) return null;
        try {
            UUID token = UUID.fromString(command.substring(prefix.length()));
            return command(token).equals(command) ? token : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    public static Component message(String sender, String title, UUID token) {
        String label = title == null ? "" : title.replaceAll("[\\r\\n\\t]+", " ").strip();
        Component link = Component.translatable("minesystem.cards.share.receive")
                .withStyle(style -> style.withColor(ChatFormatting.GOLD).withUnderlined(true)
                        .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command(token)))
                        .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                                Component.translatable("minesystem.cards.share.hover"))));
        return Component.literal(ModTag.prefix()).append(Component.translatable(
                "minesystem.cards.share.message", sender, label)).append(" ").append(link);
    }
}
