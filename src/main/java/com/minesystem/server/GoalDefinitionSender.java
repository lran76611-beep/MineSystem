package com.minesystem.server;

import com.minesystem.net.AisysNetwork;
import com.minesystem.net.GoalDefinitionPacket;
import com.mojang.logging.LogUtils;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.network.PacketDistributor;
import org.slf4j.Logger;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pushes the server's goal-set definitions to a joining player on a dedicated server.
 *
 * <p>An integrated server shares its config directory with the client, so it must not push a
 * duplicate copy. A dedicated server is the only side that has {@code presets/goals/*.json}; it
 * sends every valid document in bounded fragments followed by the end marker.
 */
public final class GoalDefinitionSender {

    private static final Logger LOGGER = LogUtils.getLogger();

    private GoalDefinitionSender() {
    }

    public static void sendTo(ServerPlayer player) {
        if (player == null || player.getServer() == null || !player.getServer().isDedicatedServer()) {
            return;
        }
        File dir = FMLPaths.CONFIGDIR.get().resolve("minesystem/presets/goals").toFile();
        Map<String, String> documents = readDocuments(dir);
        int sentFiles = 0;
        for (Map.Entry<String, String> entry : documents.entrySet()) {
            try {
                List<GoalDefinitionPacket> parts = GoalDefinitionPacket.split(entry.getKey(), entry.getValue());
                for (GoalDefinitionPacket part : parts) {
                    AisysNetwork.CHANNEL_INSTANCE.send(PacketDistributor.PLAYER.with(() -> player), part);
                }
                sentFiles++;
            } catch (GoalDefinitionPacket.TooLargeException | IllegalArgumentException bad) {
                LOGGER.warn("[minesystem] skipping goal definition {} for {}: {}",
                        entry.getKey(), player.getName().getString(), bad.getMessage());
            }
        }
        AisysNetwork.CHANNEL_INSTANCE.send(PacketDistributor.PLAYER.with(() -> player), GoalDefinitionPacket.end());
        LOGGER.info("[minesystem] pushed {} goal definition file(s) to {}",
                sentFiles, player.getName().getString());
    }

    static Map<String, String> readDocuments(File dir) {
        Map<String, String> result = new LinkedHashMap<>();
        if (dir == null || !dir.isDirectory()) return result;
        File[] files = dir.listFiles((d, name) -> name.toLowerCase().endsWith(".json"));
        if (files == null) return result;
        Arrays.sort(files, Comparator.comparing(File::getName));
        for (File file : files) {
            try {
                String json = Files.readString(file.toPath(), StandardCharsets.UTF_8);
                if (json != null && !json.isBlank()) {
                    result.put(file.getName(), json);
                }
            } catch (Exception unreadable) {
                LOGGER.warn("[minesystem] cannot read goal definition {}: {}", file.getName(), unreadable.toString());
            }
        }
        return result;
    }
}
