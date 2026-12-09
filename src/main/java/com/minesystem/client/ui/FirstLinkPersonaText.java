package com.minesystem.client.ui;

import com.minesystem.persona.Persona;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.ArrayList;
import java.util.List;

/**
 * What the first-link page says about a persona, from the same language keys the persona chooser reads:
 * the role line, the player-facing description and the tags. Player-written personas, which have no keys,
 * get the chooser's generic text.
 */
@OnlyIn(Dist.CLIENT)
public final class FirstLinkPersonaText {

    private FirstLinkPersonaText() {
    }

    public static String name(Persona persona) {
        return PublicPersonaText.name(persona);
    }

    public static String role(Persona persona) {
        return Component.translatable(AisysPersonaUi.personaKey(persona, "role",
                "minesystem.personas.role.unavailable")).getString();
    }

    public static String description(Persona persona) {
        return Component.translatable(AisysPersonaUi.personaKey(persona, "description",
                "minesystem.personas.description.unavailable")).getString();
    }

    /** At most {@code limit} tags, already translated. */
    public static List<String> tags(Persona persona, int limit) {
        List<String> tags = new ArrayList<>();
        for (String key : AisysPersonaUi.tagKeys(persona)) {
            if (tags.size() >= limit) break;
            tags.add(Component.translatable(key).getString());
        }
        return tags;
    }
}
