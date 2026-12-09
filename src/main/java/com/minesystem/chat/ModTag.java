package com.minesystem.chat;

/**
 * The mod's own name in chat, for the lines that are the mod speaking rather than the companion.
 *
 * <p>Two things say their name in a chat bar: the character, who is called whatever her persona's
 * codename says ({@link CompanionTag}), and the mod itself, which is called this. The split is not
 * cosmetic. Personas live in the client's config, so the server half has no codename to ask for -
 * and a server that invented one, or that borrowed the client's, would be putting words in the
 * character's mouth. {@code /minesystemserver} output is the mod reporting on its own ledger, and it
 * says so.
 *
 * <p>Side-agnostic on purpose: this is the one tag that has to work on a dedicated server, where
 * no client exists to ask. Nothing here may touch a client-only class.
 */
public final class ModTag {

    /** The mod's own tag, without brackets. */
    public static final String NAME = "MineSystem";

    private ModTag() {
    }

    /** The prefix a mod-owned chat line starts with, trailing space included. */
    public static String prefix() {
        return "[" + NAME + "] ";
    }
}
