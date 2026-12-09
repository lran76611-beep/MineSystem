package com.minesystem.chat;

import com.minesystem.persona.Persona;
import com.minesystem.persona.PersonaRegistry;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

/**
 * What the companion is called in the chat bar: her codename.
 *
 * <p>The mod used to write {@code [AI]} on every line it produced, which named the implementation
 * rather than the character. The player is talking to a person with a name, and the name already
 * exists - the persona's codename, the public designation that works from the first conversation,
 * which is the point of having one. A chat bar that says "AI" says the player is talking to a
 * feature.
 *
 * <p><b>The codename and not the real name</b>, even after the reveal. The true name is withheld
 * everywhere else until the facet that gives it unlocks - it is not in the alias list, so it cannot
 * even be typed - and a tag is the most public surface there is: it would appear on every line of
 * every session, including the ones before the character said it, and it would be the one place the
 * player could not help reading it. What was given in one conversation is not a label for all of
 * them.
 *
 * <p>Every line goes through {@link #prefix()} at the moment it is rendered, never cached: the
 * player can switch personas mid-session, and a cached tag would keep announcing the one that left.
 */
@OnlyIn(Dist.CLIENT)
public final class CompanionTag {

    private CompanionTag() {
    }

    /** The tag for whoever is speaking right now. */
    public static String prefix() {
        return tagFor(PersonaRegistry.active());
    }

    /**
     * The tag for a persona: its codename in brackets, or the mod's own tag when it has none.
     *
     * <p>A blank codename and no persona at all are the same case and get the same answer. Before a
     * world is bound nothing has said which character is present, and naming one anyway - the
     * built-in default, say - would put her name on lines the player reads while there is no
     * companion in the world at all: the API page, a voice test, a config report. Those are the mod
     * talking, so {@link ModTag} is what they wear.
     *
     * <p>Pure, and takes the persona rather than looking it up, so the rule can be checked without a
     * client - which is the only way to check the fallback, since the live lookup needs a world.
     */
    public static String tagFor(Persona persona) {
        String codename = persona == null ? "" : persona.codename;
        if (codename == null || codename.isBlank()) return ModTag.prefix();
        return "[" + codename + "] ";
    }
}
