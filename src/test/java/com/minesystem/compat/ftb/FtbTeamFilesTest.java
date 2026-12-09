package com.minesystem.compat.ftb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

/**
 * Finding which of FTB's team files belongs to a player.
 *
 * <p>FTB stores progress per team, so this is the step that decides whose history is being read -
 * and getting it wrong is not a small error: it would attribute one player's finished quests to
 * another, and they would be told they had already done work they had not. That is why the answer
 * "unknown" exists here instead of a best guess, and why it is tested as carefully as the found case.
 *
 * <p>The fixtures are the two shapes FTB actually writes: a player's own team (named after their
 * uuid) and a party team (named after the party, listing its members).
 */
class FtbTeamFilesTest {

    private static final UUID ALICE = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID BOB = UUID.fromString("22222222-2222-2222-2222-222222222222");
    private static final UUID PARTY = UUID.fromString("33333333-3333-3333-3333-333333333333");

    /** A team file as FTB writes one: progress maps, and per-player data when it is not default. */
    private static String teamFile(String teamUuid, String name, String... playerDataUuids) {
        StringBuilder players = new StringBuilder();
        for (String id : playerDataUuids) {
            players.append("\t\t\t\"").append(id).append("\": { pinnedQuests: [ 1L ] }\n");
        }
        return """
                {
                	version: 2
                	uuid: "%s"
                	name: "%s"
                	lock: false
                	task_progress: { 1234567890ABCDEF: 5L }
                	completed: { 7942A6A571A4C5EB: 1700000000000L }
                	player_data: {
                %s			}
                }
                """.formatted(teamUuid, name, players);
    }

    private static Path worldWith(@TempDir Path dir, String fileName, String content) throws Exception {
        Path folder = dir.resolve(FtbTeamFiles.FOLDER);
        Files.createDirectories(folder);
        Files.writeString(folder.resolve(fileName), content, StandardCharsets.UTF_8);
        return dir;
    }

    @Test
    void aPlayerPlayingAloneIsFoundByTheirOwnUuid(@TempDir Path dir) throws Exception {
        // FTB Teams documents a player team's id as "a valid player UUID", and that its team id is
        // the player's id when they are not in a party - so this is exact, not a heuristic.
        Path world = worldWith(dir, ALICE + ".snbt", teamFile(ALICE.toString(), "Alice"));

        java.io.File found = FtbTeamFiles.forPlayer(world, ALICE);
        assertNotNull(found, "the player's own team file must be found");
        assertEquals(ALICE + ".snbt", found.getName());
    }

    @Test
    void aPartyMemberIsFoundThroughTheirPerPlayerData(@TempDir Path dir) throws Exception {
        // No file is named after them, so the only way to know which team they are on is the
        // per-player data FTB writes into the team's own file.
        Path world = worldWith(dir, PARTY + ".snbt",
                teamFile(PARTY.toString(), "The Party", ALICE.toString(), BOB.toString()));

        java.io.File found = FtbTeamFiles.forPlayer(world, ALICE);
        assertNotNull(found, "a party member must be found by their own data");
        assertEquals(PARTY + ".snbt", found.getName());
        assertEquals(found, FtbTeamFiles.forPlayer(world, BOB), "both members resolve to the team");
    }

    @Test
    void aStrangerIsNotGivenSomebodyElsesProgress(@TempDir Path dir) throws Exception {
        // The case the "unknown" answer exists for. Attributing this team to a player who is not in
        // it would tell them they had already finished quests they have never seen.
        Path world = worldWith(dir, PARTY + ".snbt",
                teamFile(PARTY.toString(), "The Party", ALICE.toString()));

        assertNull(FtbTeamFiles.forPlayer(world, BOB), "Bob is not in this party");
        assertNull(FtbTeamFiles.forPlayer(world, UUID.randomUUID()), "and neither is anyone else");
    }

    @Test
    void aWorldWithNoTeamFilesAnswersUnknown(@TempDir Path dir) throws Exception {
        Files.createDirectories(dir.resolve(FtbTeamFiles.FOLDER));
        assertNull(FtbTeamFiles.forPlayer(dir, ALICE));
        assertEquals(0, FtbTeamFiles.count(dir));
    }

    @Test
    void aMissingWorldFolderAnswersUnknownRatherThanFailing(@TempDir Path dir) {
        // A world that has never run FTB has no such folder at all, which is the ordinary case for
        // most worlds and must not be an error.
        assertNull(FtbTeamFiles.forPlayer(dir.resolve("no-such-world"), ALICE));
        assertNull(FtbTeamFiles.forPlayer(null, ALICE));
        assertNull(FtbTeamFiles.forPlayer(dir, null));
        assertEquals(0, FtbTeamFiles.count(dir.resolve("no-such-world")));
    }

    @Test
    void anUnreadableTeamFileIsSkippedNotTrusted(@TempDir Path dir) throws Exception {
        // A half-written or corrupt team file must not become somebody's progress, and it must not
        // stop a readable one from being found either.
        Path world = worldWith(dir, "BROKEN.snbt", "{ uuid: \"ABC\" task_progress: [ ");
        Files.writeString(world.resolve(FtbTeamFiles.FOLDER).resolve(ALICE + ".snbt"),
                teamFile(ALICE.toString(), "Alice"), StandardCharsets.UTF_8);

        java.io.File found = FtbTeamFiles.forPlayer(world, ALICE);
        assertNotNull(found, "the readable file is still found");
        assertEquals(ALICE + ".snbt", found.getName());
    }

    @Test
    void theProgressInATeamFileIsReadable(@TempDir Path dir) throws Exception {
        // The resolver and the reader have to agree about where the numbers are, so the file the
        // resolver picks is opened and its contents checked. Note the two different id forms: a team
        // file is named after a UUID, while the quest and task ids inside it are FTB's 16-hex codes.
        Path world = worldWith(dir, BOB + ".snbt", teamFile(BOB.toString(), "Bob"));

        java.io.File found = FtbTeamFiles.forPlayer(world, BOB);
        assertNotNull(found);

        FtbProgress progress = FtbProgress.fromFile(found);
        // The two maps hold different ids, which is what a real file looks like: one quest finished,
        // and a different task part-way through.
        assertTrue(progress.isCompleted("7942A6A571A4C5EB"),
                "the completed map was read from the team file");
        assertEquals(5L, progress.progressOf("1234567890ABCDEF"),
                "and the task-progress map too");
        assertFalse(progress.isCompleted("1234567890ABCDEF"),
                "the two maps are not the same map");
    }

    @Test
    void aTeamFileThatNamesThePlayerInUnrelatedTextIsNotTaken(@TempDir Path dir) throws Exception {
        // Only the per-player data block counts as membership: a team whose *name* happens to
        // contain a uuid is not that player's team.
        Path world = worldWith(dir, PARTY + ".snbt",
                teamFile(PARTY.toString(), "Team " + ALICE));
        assertNull(FtbTeamFiles.forPlayer(world, ALICE));
    }

    @Test
    void theMapKeysAreHexAndNotDecimal(@TempDir Path dir) throws Exception {
        // A real defect this pins, found by a test that failed: FTB keys its maps with 16-character
        // hex object ids, and they were being parsed as decimal numbers. Every key threw, the catch
        // swallowed it, and the whole backfill read nothing at all while leaving no trace - so a
        // player's finished quests were silently re-offered to them.
        Path world = worldWith(dir, ALICE + ".snbt", teamFile(ALICE.toString(), "Alice"));
        java.io.File found = FtbTeamFiles.forPlayer(world, ALICE);
        assertNotNull(found);

        FtbProgress progress = FtbProgress.fromFile(found);

        // Read through the same parser the lookup uses, so a key stored one way and looked up
        // another cannot pass.
        String completedHex = "7942A6A571A4C5EB";
        assertNotNull(FtbProgress.idOf(completedHex));
        assertTrue(progress.isCompleted(completedHex),
                "a hex-keyed entry must be found: " + progress.allCompleted());
        assertEquals(1, progress.allCompleted().size(), "and there is exactly one of them");
    }
}
