package com.minesystem.recognize;

import java.util.Locale;
import java.util.UUID;

/** Deterministic classifiers for gameplay evidence; never guesses from display names or paths. */
public final class GameplayEvidenceClassifier {
    private GameplayEvidenceClassifier() {}
    public static String modNamespace(String registryId) {
        if (registryId == null) return null;
        int separator = registryId.indexOf(':');
        if (separator <= 0 || separator == registryId.length() - 1) return null;
        String namespace = registryId.substring(0, separator).toLowerCase(Locale.ROOT);
        return namespace.equals("minecraft") || !namespace.matches("[a-z0-9_.-]+") ? null : namespace;
    }
    public static String successfulModUseNamespace(String registryId, boolean completedSuccessfully) {
        return completedSuccessfully ? modNamespace(registryId) : null;
    }
    /** level must be an actual Forge tier-order position or an explicit semantic tag rank. */
    public static String meaningfulToolTier(String registryId, String equipmentKind, int tierLevel) {
        if (registryId == null || equipmentKind == null || equipmentKind.isBlank() || tierLevel <= 0) return null;
        int separator = registryId.indexOf(':');
        if (separator <= 0 || separator == registryId.length() - 1) return null;
        String namespace = registryId.substring(0, separator).toLowerCase(Locale.ROOT);
        if (!namespace.matches("[a-z0-9_.-]+")) return null;
        return "equipment:" + namespace + ":" + equipmentKind.toLowerCase(Locale.ROOT) + ":tier:" + tierLevel;
    }
    public static boolean isWorkstation(String registryId, boolean explicitlyTagged) {
        if (explicitlyTagged) return true;
        return registryId != null && java.util.Set.of("minecraft:crafting_table", "minecraft:smithing_table",
                "minecraft:anvil", "minecraft:blast_furnace", "minecraft:smoker",
                "minecraft:stonecutter", "minecraft:brewing_stand").contains(registryId);
    }
    public static boolean successfulPlacement(boolean cancelled, boolean authoritativeCompletion) {
        return !cancelled && authoritativeCompletion;
    }
    public static int semanticTierLevel(boolean tier1, boolean tier2, boolean tier3, boolean tier4) {
        int count = (tier1 ? 1 : 0) + (tier2 ? 1 : 0) + (tier3 ? 1 : 0) + (tier4 ? 1 : 0);
        if (count != 1) return 0;
        return tier4 ? 4 : tier3 ? 3 : tier2 ? 2 : 1;
    }
    public static boolean sameSession(UUID owner, UUID activeOwner, Object world, Object activeWorld) {
        return sameOwner(owner, activeOwner) && world != null && world == activeWorld;
    }
    public static boolean sameOwner(UUID eventOwner, UUID localOwner) {
        return eventOwner != null && eventOwner.equals(localOwner);
    }
}
