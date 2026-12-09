package com.minesystem.server;

import com.minesystem.compat.ftb.FtbImport;
import com.minesystem.compat.ftb.FtbTeamFiles;
import com.minesystem.compat.ftb.FtbProgress;
import com.minesystem.server.QuestLedger.PlayerRecord;
import com.mojang.logging.LogUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;

import java.nio.file.Path;
import java.util.List;

/**
 * Adopts what an established world has already done, on the server.
 *
 * <p>This is the half that could not work from the client, and the reason is worth stating plainly:
 * on a server the world save is not on the player's machine, so a client cannot read the pack's own
 * record of progress - and the server must not ask it to, because that record lives in a file only
 * the server can open. So the import runs here, against the server's world folder.
 *
 * <p>Doing it here also removes a correctness problem the client version had: FTB stores progress
 * per <em>team</em>, and the server is the side that can see every team file. A client could only
 * have guessed which one was its own.
 *
 * <p>Two rules carried over, both about not paying twice:
 *
 * <ul>
 *   <li>a quest the pack counts as finished is finished in the ledger and its rewards are marked
 *       claimed, not granted - the player already received whatever FTB promised;</li>
 *   <li>a task the pack had part-way sets its step's progress, and only upward.</li>
 * </ul>
 *
 * <p>Nothing here pays anything. Adopting history is not the same as awarding it, and the distinction
 * is the difference between adapting to an old save and inventing a pile of items for it.
 */
public final class ServerFtbBackfill {

    private static final Logger LOGGER = LogUtils.getLogger();

    private ServerFtbBackfill() {
    }

    /**
     * Reads the pack's record for one player and writes it into the ledger.
     *
     * <p>Run once per player per session, from the login handshake.
     *
     * @return how many quests were adopted as finished
     */
    public static int apply(MinecraftServer server, ServerPlayer player) {
        if (server == null || player == null) return 0;
        try {
            Path root = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT);
            if (FtbTeamFiles.count(root) == 0) return 0;

            // The team is asked of FTB Teams first and the files only as a fallback - see
            // FtbTeamFiles.resolve. A stale team answer would read another player's history.
            FtbProgress progress = FtbProgress.fromFile(FtbTeamFiles.resolve(server, player));
            if (progress == null || progress.isEmpty()) return 0;

            QuestLedger ledger = QuestLedger.of(server);
            PlayerRecord record = ledger.record(player.getUUID());
            int adopted = adopt(QuestAuthority.questsFor(player), progress, record,
                    System.currentTimeMillis());
            if (adopted > 0) {
                ledger.setDirty();
                LOGGER.info("[minesystem] adopted {} finished quest(s) from FTB for {}",
                        adopted, player.getName().getString());
            }
            return adopted;
        } catch (Throwable t) {
            // A pack's history failing to read must never stop a player joining.
            LOGGER.warn("[minesystem] FTB backfill failed for {}: {}",
                    player.getName().getString(), t.toString());
            return 0;
        }
    }

    /**
     * The adoption rules, as a pure function.
     *
     * <p>Split from the file reading so they can be checked without a server: these rules decide
     * whose work is recognised and, more importantly, what must not be paid twice. A rule that can
     * only be exercised on a running server is a rule nobody exercises - and the one that matters
     * most here is the quiet one: a quest the pack already finished must arrive with its rewards
     * settled, because the player received them through FTB.
     *
     * @param quests   the quests as this mod sees them, with imported ids
     * @param progress what the pack recorded
     * @param record   the ledger to write into, changed in place
     * @param now      the time to stamp when the pack's own time is unknown
     * @return how many quests were adopted as finished
     */
    public static int adopt(List<com.minesystem.tasks.Quest> quests, FtbProgress progress,
                            PlayerRecord record, long now) {
        if (quests == null || progress == null || record == null) return 0;
        int adopted = 0;

        for (com.minesystem.tasks.Quest quest : quests) {
            String ftbId = FtbProgress.ftbIdOf(quest.id);
            if (ftbId == null) continue;

            if (progress.isCompleted(ftbId)) {
                // Completion proves progress, not that the player claimed any reward.
                if (record.completed.containsKey(quest.id)) continue;
                long when = progress.completedAt(ftbId);
                long stamped = when > 0 ? when : now;
                record.completed.put(quest.id, stamped);
                for (com.minesystem.tasks.Step step : quest.steps) {
                    record.stepProgress.put(QuestAuthority.stepKey(quest.id, step.id),
                            Math.max(step.amount, step.progress));
                }
                adopted++;
                continue;
            }

            for (com.minesystem.tasks.Step step : quest.steps) {
                if (step.sourceId == null || step.sourceId.isBlank()) continue;
                long packed = progress.progressOf(step.sourceId);
                if (packed <= 0) continue;
                // Only upward: a smaller number from the pack must not undo progress this mod has
                // already recorded for the same step.
                String key = QuestAuthority.stepKey(quest.id, step.id);
                long stored = record.stepProgress.getOrDefault(key, 0L);
                if (packed > stored) record.stepProgress.put(key, packed);
            }
        }
        return adopted;
    }

    /**
     * Imports the pack's quest definitions on the server, if there are any and they changed.
     *
     * <p>Run at server start rather than per player: the definitions are the same for everyone, and
     * the output belongs in the server's own config where {@code QuestLines} reads it.
     */
    public static void importDefinitions() {
        try {
            // The import is a file comparison, so this costs a few stat calls when nothing changed.
            if (FtbImport.refresh()) {
                // It wrote a goal set, so the goal cache is what is stale.
                com.minesystem.goals.GoalRegistry.invalidate();
                LOGGER.info("[minesystem] server imported the pack's FTB quests as goals");
            }
        } catch (Throwable t) {
            LOGGER.warn("[minesystem] server FTB import skipped: {}", t.toString());
        }
    }
}