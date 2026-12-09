package com.minesystem.compat.ftb;

import dev.ftb.mods.ftbquests.client.ClientQuestFile;
import net.minecraftforge.fml.ModList;

/** Optional client-only navigation into FTB Quests; it never changes quest progress or rewards. */
public final class FtbNavigation {
    private FtbNavigation() {
    }

    /** True when the optional FTB Quests client API is available in this runtime. */
    public static boolean installed() {
        try {
            return ModList.get() != null && ModList.get().isLoaded("ftbquests");
        } catch (Throwable unavailable) {
            return false;
        }
    }

    /** True when the target is a valid loaded FTB quest id. */
    public static boolean canOpen(String questId) {
        if (!installed()) return false;
        Long id = parseId(questId);
        if (id == null) return false;
        try {
            ClientQuestFile file = ClientQuestFile.INSTANCE;
            return file != null && file.getQuest(id) != null;
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    /** Opens the FTB quest book at the target, without claiming or mutating anything. */
    public static boolean open(String questId) {
        if (!canOpen(questId)) return false;
        try {
            ClientQuestFile.openBookToQuestObject(parseId(questId));
            return true;
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    private static Long parseId(String questId) {
        if (questId == null || questId.isBlank()) return null;
        try {
            return Long.parseUnsignedLong(questId.trim(), 16);
        } catch (NumberFormatException invalid) {
            return null;
        }
    }
}
