package com.minesystem.state;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The slot store: creating, listing, renaming, deleting and switching, plus the
 * one-shot migration of the pre-slot layout.
 */
class CompanionSlotsTest {

    @Test
    void malformedOwnershipCannotBeListedActivatedRenamedOrDeleted(@TempDir Path dir) throws Exception {
        CompanionContext context = new CompanionContext(dir.toFile());
        context.refresh("sp_corrupt-owner");
        CompanionSlots slots = context.slots();
        CompanionSlot live = slots.active();
        assertTrue(context.activate(live.id()));
        CompanionSlot broken = slots.create("other", "other-persona");
        Path meta = broken.dir().toPath().resolve("slot.json");
        for (String invalid : List.of("not-json", "{}", "{\"affinity\":null}",
                "{\"name\":\"Played\"}", "{\"name\":\"Played\",\"affinity\":null}", "{\"unknown\":true}",
                "{\"id\":\"foreign\",\"persona\":\"observer\"}",
                "{\"id\":\"" + broken.id() + "\",\"persona\":7}")) {
            Files.writeString(meta, invalid, StandardCharsets.UTF_8);
            var modified = Files.getLastModifiedTime(meta);
            assertNull(slots.personaOf(broken), "unknown owner never defaults to observer");
            assertNull(CompanionState.loadReadOnly(broken.dir(), broken.id(), "observer"),
                    "read-only inspection uses the same fail-closed ownership rules");
            assertFalse(slots.slotsFor("observer").contains(broken));
            assertFalse(context.activate(broken.id()));
            assertFalse(context.switchSlot(broken.id()));
            assertFalse(slots.rename(broken.id(), "overwrite"));
            assertFalse(slots.remove(broken.id()));
            assertEquals(live.id(), slots.active().id());
            assertEquals(invalid, Files.readString(meta));
            assertEquals(modified, Files.getLastModifiedTime(meta));
        }
        Files.writeString(meta, "{\"name\":\"played\",\"affinity\":{\"trust\":12}}", StandardCharsets.UTF_8);
        assertEquals("observer", slots.personaOf(broken), "legacy state without id or persona belongs to observer");
        assertTrue(slots.slotsFor("observer").contains(broken), "authentic legacy state remains visible");
        assertNotNull(CompanionState.loadReadOnly(broken.dir(), broken.id(), "observer"));
        Files.writeString(meta, "{\"id\":\"" + broken.id() + "\"}", StandardCharsets.UTF_8);
        assertEquals("observer", slots.personaOf(broken), "valid identity metadata retains its default owner");
        assertNull(CompanionState.loadReadOnly(broken.dir(), broken.id(), "other-persona"));
        Files.writeString(meta, "{}", StandardCharsets.UTF_8);
        assertNull(slots.personaOf(broken), "an empty object is not legacy ownership metadata");
        assertNull(CompanionState.loadReadOnly(broken.dir(), broken.id(), "observer"));
    }

    @Test
    void reopenedSlotsRetainTheRealNonObserverCurrentOwner(@TempDir Path dir) {
        CompanionSlots slots = CompanionSlots.open(dir.toFile(), "sp_current-owner");
        CompanionSlot other = slots.create("other", "other-persona");
        slots.activate(other.id());
        CompanionSlots reopened = CompanionSlots.open(dir.toFile(), "sp_current-owner");
        assertTrue(reopened.isActivated());
        assertEquals("other-persona", reopened.personaOf(reopened.active()));
    }

    @Test
    void aFreshSaveGetsOneDefaultSlot(@TempDir Path dir) {
        CompanionSlots slots = CompanionSlots.open(dir.toFile(), "sp_test");
        assertEquals(1, slots.all().size(), "a new save starts with one usable slot");
        CompanionSlot active = slots.active();
        assertNotNull(active);
        assertTrue(active.exists());
        assertEquals("默认", active.name());
    }

    @Test
    void createSwitchRenameAndDelete(@TempDir Path dir) {
        CompanionSlots slots = CompanionSlots.open(dir.toFile(), "sp_test");
        CompanionSlot first = slots.active();
        CompanionSlot second = slots.create("第二档");
        assertNotNull(second);
        assertEquals(2, slots.all().size());

        slots.activate(second.id());
        assertEquals(second.id(), slots.active().id());
        assertTrue(slots.rename(second.id(), "改过名"));
        assertEquals("改过名", slots.find(second.id()).name());

        // Active choice and renamed identity persist across a reopen.
        CompanionSlots reopened = CompanionSlots.open(dir.toFile(), "sp_test");
        assertEquals(second.id(), reopened.active().id(), "the active slot must persist");
        assertEquals("改过名", reopened.find(second.id()).name(), "the name must persist");

        // Deletion is allowed only after the target is no longer current.
        reopened.activate(first.id());
        assertTrue(reopened.remove(second.id()));
        assertEquals(1, reopened.all().size());
        assertFalse(second.dir().exists(), "the slot folder must be gone");
        assertNotNull(reopened.active());
    }


    @Test
    void activeSlotCannotBeDeletedButAnInactiveSlotCan(@TempDir Path dir) {
        CompanionSlots slots = CompanionSlots.open(dir.toFile(), "sp_test");
        CompanionSlot active = slots.active();
        CompanionSlot other = slots.create("第二档");
        slots.activate(other.id());
        assertFalse(slots.remove(other.id()), "the active slot is protected even when another slot exists");
        slots.activate(active.id());
        assertTrue(slots.remove(other.id()), "an inactive, non-final slot can be removed");
    }

    @Test
    void failedRenameKeepsTheInMemoryIdentity(@TempDir Path dir) throws Exception {
        CompanionSlots slots = CompanionSlots.open(dir.toFile(), "sp_test");
        CompanionSlot slot = slots.create("original", "observer");
        Path meta = slot.dir().toPath().resolve("slot.json");
        Files.delete(meta);
        Files.createDirectory(meta);
        Files.writeString(meta.resolve("blocker"), "keep directory nonempty", StandardCharsets.UTF_8);

        assertFalse(slots.rename(slot.id(), "replacement"));
        assertEquals("original", slot.name());
        assertEquals(slot.id(), slots.find(slot.id()).id());
    }

    @Test
    void theLastSlotCannotBeDeleted(@TempDir Path dir) {
        CompanionSlots slots = CompanionSlots.open(dir.toFile(), "sp_test");
        assertFalse(slots.remove(slots.active().id()), "there must always be one slot left");
        assertEquals(1, slots.all().size());
    }

    @Test
    void twoSavesKeepSeparateSlotSets(@TempDir Path dir) {
        CompanionSlots a = CompanionSlots.open(dir.toFile(), "sp_alpha");
        a.create("alpha-2");
        CompanionSlots b = CompanionSlots.open(dir.toFile(), "sp_beta");
        assertEquals(1, b.all().size(), "one save's slots must not appear in another");
    }

    @Test
    void theLegacyLayoutIsMigratedOnceIntoTheDefaultSlot(@TempDir Path dir) throws Exception {
        // The pre-slot layout: global companion.json, worlds/<key>/ files, quests/<key>.json.
        File base = new File(dir.toFile(), "minesystem");
        File worlds = new File(base, "worlds/sp_old");
        File quests = new File(base, "quests");
        assertTrue(worlds.mkdirs() && quests.mkdirs());

        Files.writeString(new File(base, "companion.json").toPath(),
                "{\"persona\":\"observer\",\"affinity\":{\"closeness\":42},"
                        + "\"lastAffinityReviewDay\":17,\"lastAffinityReviewEvidenceHash\":\"hash\"}", StandardCharsets.UTF_8);
        Files.writeString(new File(worlds, "chat.jsonl").toPath(), "{\"role\":\"user\"}\n", StandardCharsets.UTF_8);
        Files.writeString(new File(worlds, "goals.json").toPath(), "{\"goalSetId\":\"survival\"}", StandardCharsets.UTF_8);
        Files.writeString(new File(quests, "sp_old.json").toPath(), "[]", StandardCharsets.UTF_8);

        CompanionSlots slots = CompanionSlots.open(dir.toFile(), "sp_old");
        CompanionSlot slot = slots.active();

        // Persona and affinity live in slot.json (merged, not copied beside it).
        assertTrue(new File(slot.dir(), "slot.json").isFile(), "slot metadata present");
        assertTrue(new File(slot.dir(), "chat.jsonl").isFile(), "chat migrated");
        assertTrue(new File(slot.dir(), "goals.json").isFile(), "goals migrated");
        assertTrue(new File(slot.dir(), "quests.json").isFile(), "quests migrated");

        // The migration loads into the state too.
        CompanionState state = CompanionState.load(slot.dir());
        assertEquals(42, state.affinity().get("closeness"));
        assertEquals(17, state.lastAffinityReviewDay(), "review day must survive legacy migration");
        assertEquals("hash", state.lastAffinityReviewEvidenceHash(),
                "review evidence fingerprint must survive legacy migration");

        // Second open is a no-op: an edited file must survive.
        Files.writeString(new File(slot.dir(), "chat.jsonl").toPath(), "EDITED\n", StandardCharsets.UTF_8);
        CompanionSlots again = CompanionSlots.open(dir.toFile(), "sp_old");
        assertEquals(1, again.all().size(), "no second slot is created by a re-open");
        assertEquals("EDITED\n",
                Files.readString(new File(again.active().dir(), "chat.jsonl").toPath(), StandardCharsets.UTF_8),
                "a re-open must not overwrite an edited file");
        // And the originals are left alone for a downgrade.
        assertTrue(new File(base, "companion.json").isFile(), "legacy files are kept");
    }

    @Test
    void anUnknownActiveIdFallsBackToAnExistingSlot(@TempDir Path dir) throws Exception {
        File saveDir = new File(new File(dir.toFile(), "minesystem/saves"), "sp_test");
        assertTrue(saveDir.mkdirs());
        Files.writeString(new File(saveDir, "active.json").toPath(), "{\"active\":\"gone\"}",
                StandardCharsets.UTF_8);

        CompanionSlots slots = CompanionSlots.open(dir.toFile(), "sp_test");
        assertNotNull(slots.active(), "a dangling active id must not leave the save slotless");
        assertNull(slots.find("gone"));
    }

    @Test
    void aNewSaveIsNotActivatedAndEnteringASlotActivatesIt(@TempDir Path dir) {
        CompanionSlots slots = CompanionSlots.open(dir.toFile(), "sp_test");
        String originalActiveId = slots.active().id();
        assertFalse(slots.isActivated(), "a save with no choice made yet must be offline");

        CompanionSlot slot = slots.create("第一次", "observer");
        assertFalse(slots.isActivated(), "creating a slot is not the same as entering it");
        assertEquals(originalActiveId, slots.active().id(), "creation must not change the live slot");

        slots.activate(slot.id());
        assertTrue(slots.isActivated());

        // The activation persists with the save.
        CompanionSlots reopened = CompanionSlots.open(dir.toFile(), "sp_test");
        assertTrue(reopened.isActivated(), "an activated save must stay activated");
        assertEquals(slot.id(), reopened.active().id());
    }

    @Test
    void activationIsPerSave(@TempDir Path dir) {
        CompanionSlots alpha = CompanionSlots.open(dir.toFile(), "sp_alpha");
        CompanionSlot slot = alpha.create("a", "observer");
        alpha.activate(slot.id());
        assertTrue(alpha.isActivated());

        CompanionSlots beta = CompanionSlots.open(dir.toFile(), "sp_beta");
        assertFalse(beta.isActivated(), "one save's activation must not leak into another");
    }

    @Test
    void migratedLegacyDataStillNeedsAChoice(@TempDir Path dir) throws Exception {
        File base = new File(dir.toFile(), "minesystem");
        File worlds = new File(base, "worlds/sp_old");
        assertTrue(worlds.mkdirs());
        Files.writeString(new File(base, "companion.json").toPath(),
                "{\"persona\":\"observer\",\"affinity\":{\"closeness\":7}}", StandardCharsets.UTF_8);
        Files.writeString(new File(worlds, "chat.jsonl").toPath(), "{\"role\":\"user\"}\n",
                StandardCharsets.UTF_8);

        CompanionSlots slots = CompanionSlots.open(dir.toFile(), "sp_old");
        // The data is there, but the player still has to make the choice.
        assertFalse(slots.isActivated(), "an upgrade must not come online by itself");
        CompanionState migrated = CompanionState.load(slots.active().dir());
        assertEquals(7, migrated.affinity().get("closeness"), "the old affinity must survive migration");
    }

    @Test
    void slotsAreGroupedByPersona(@TempDir Path dir) {
        CompanionSlots slots = CompanionSlots.open(dir.toFile(), "sp_test");
        CompanionSlot observer = slots.create("观测者档", "observer");
        CompanionSlot other = slots.create("别人格档", "other");
        slots.activate(observer.id());

        List<CompanionSlot> observerSlots = slots.slotsFor("observer");
        // The auto-created 默认 slot is an observer run too, so both belong here -
        // and the other persona's slot must not.
        assertTrue(observerSlots.stream().anyMatch(s -> s.id().equals(observer.id())),
                "the observer run must be listed under its persona");
        assertTrue(observerSlots.stream().noneMatch(s -> s.id().equals(other.id())),
                "another persona's run must not be listed");
        assertEquals("other", slots.personaOf(other), "a slot remembers whose run it is");
        assertEquals(1, slots.slotsFor("other").size(), "the other persona sees only its own");
    }

    @Test
    void switchingSlotsRepointsBothTheStateAndTheConversation(@TempDir Path dir) throws Exception {
        // Through the context's own store: without a game running, the world key
        // falls back, so the slots it will switch within are the ones it opens.
        CompanionContext context = new CompanionContext(dir.toFile());
        CompanionSlots slots = context.slots();
        CompanionSlot first = slots.create("第一", "observer");
        CompanionSlot second = slots.create("第二", "observer");

        context.switchSlot(first.id());

        // Give the first slot some history and a distinguishing affinity.
        context.state().affinity().set(com.minesystem.affinity.Affinity.CLOSENESS, 33);
        context.state().saveMeta();
        context.chatStore().add(com.minesystem.llm.LlmClient.userMsg("第一档的话"));
        File firstLog = context.chatStore().file();

        // Switching must move BOTH the state and the conversation - the agent and the
        // chat page read these from different places, and leaving one behind is what
        // made a reopened conversation show no history.
        context.switchSlot(second.id());
        assertEquals(0, context.state().affinity().get(com.minesystem.affinity.Affinity.CLOSENESS),
                "a fresh slot must not inherit the other's affinity");
        assertFalse(firstLog.equals(context.chatStore().file()),
                "the conversation must move with the slot");
        assertTrue(context.chatStore().history().isEmpty(),
                "the new slot starts with no conversation");

        // And switching back restores the first slot's own log.
        context.switchSlot(first.id());
        assertEquals(1, context.chatStore().history().size(),
                "returning to a slot must restore its history");
    }

    @Test
    void creatingSavesHonoursTheNameAndKeepsNamesDistinct(@TempDir Path dir) {
        CompanionSlots slots = CompanionSlots.open(dir.toFile(), "sp_test");

        CompanionSlot named = slots.create("我的世界", "observer");
        assertEquals("我的世界", named.name(), "a requested save name must be used as given");

        // A blank name gets an ordinal default, and asking twice cannot produce two
        // rows with the same label - they would be indistinguishable in the list.
        CompanionSlot blank = slots.create("", "observer");
        assertFalse(blank.name().isBlank());

        CompanionSlot sameName = slots.create("我的世界", "observer");
        assertFalse("我的世界".equals(sameName.name()),
                "a duplicate name must be disambiguated, not silently repeated");
    }

    @Test
    void deletingASaveTakesItsStateWithIt(@TempDir Path dir) throws Exception {
        CompanionSlots slots = CompanionSlots.open(dir.toFile(), "sp_test");
        CompanionSlot first = slots.all().get(0);

        // Give the extra save a conversation of its own, then delete it.
        CompanionState state = CompanionState.load(slots.create("临时", "observer").dir());
        state.affinity().set(com.minesystem.affinity.Affinity.TRUST, 40);
        state.saveMeta();

        CompanionSlot doomed = slots.all().get(slots.all().size() - 1);
        assertTrue(slots.remove(doomed.id()));
        assertFalse(doomed.dir().exists(), "the save's folder must be gone with it");

        // The save that remains is untouched: its own state survives.
        CompanionSlots reopened = CompanionSlots.open(dir.toFile(), "sp_test");
        assertEquals(1, reopened.all().size());
        assertEquals(first.id(), reopened.all().get(0).id(), "the wrong save was removed");
    }
    @Test
    void idlessLegacySlotsRemainScopedToTheirWorldKey(@TempDir Path dir) throws Exception {
        CompanionSlots source = CompanionSlots.open(dir.toFile(), "sp_legacy-source");
        CompanionSlot played = source.active();
        Files.writeString(played.dir().toPath().resolve("slot.json"),
                "{\"name\":\"Played\",\"affinity\":{\"trust\":31}}", StandardCharsets.UTF_8);
        Path chat = played.dir().toPath().resolve("chat.jsonl");
        String history = "{\"role\":\"user\",\"content\":\"source world only\"}\n";
        Files.writeString(chat, history, StandardCharsets.UTF_8);

        CompanionSlots differentWorld = CompanionSlots.open(dir.toFile(), "sp_different-world");
        assertFalse(differentWorld.isActivated());
        assertTrue(differentWorld.slotsFor("observer").stream()
                .noneMatch(slot -> slot.dir().equals(played.dir())));
        assertNull(CompanionState.inspectionStatsReadOnly(differentWorld.active().dir()).messageCount());
        assertEquals(history, Files.readString(chat), "opening another world does not alter the legacy source");
    }

    @Test
    void sameDisplayNameAndGlobalLegacyStateCannotActivateANewWorld(@TempDir Path dir) throws Exception {
        CompanionSlots legacy = CompanionSlots.open(dir.toFile(), "sp_新的世界");
        legacy.activate(legacy.active().id());
        Path oldChat = legacy.active().dir().toPath().resolve("chat.jsonl");
        Files.writeString(oldChat, "{\"role\":\"user\",\"content\":\"old conversation\"}\n");
        String global = "{\"affinity\":{\"trust\":42},\"firstMeetingDone\":true}";
        Files.writeString(dir.resolve("minesystem/companion.json"), global);
        String firstKey = "sp_" + dir.resolve("worlds/新的世界").toAbsolutePath();
        String newKey = "sp_" + dir.resolve("worlds/新的世界 (1)").toAbsolutePath();
        CompanionSlots first = CompanionSlots.open(dir.toFile(), firstKey);
        first.activate(first.active().id());
        Files.writeString(first.active().dir().toPath().resolve("chat.jsonl"), "original path history");
        CompanionSlots fresh = CompanionSlots.open(dir.toFile(), newKey);
        assertFalse(fresh.isActivated());
        CompanionState state = CompanionState.load(fresh.active().dir());
        assertFalse(state.firstMeetingDone());
        assertEquals(0, state.affinity().get("trust"));
        assertTrue(new com.minesystem.chat.ChatStore(
                com.minesystem.chat.ChatStore.logFileFor(fresh.active().dir())).history().isEmpty());
        assertFalse(CompanionSlots.open(dir.toFile(), newKey).isActivated());
        CompanionSlots reopened = CompanionSlots.open(dir.toFile(), firstKey);
        assertTrue(reopened.isActivated());
        assertEquals("original path history", Files.readString(reopened.active().dir().toPath().resolve("chat.jsonl")));
        assertTrue(Files.readString(oldChat).contains("old conversation"));
        assertEquals(global, Files.readString(dir.resolve("minesystem/companion.json")));
    }

    @Test
    void runtimeBindingUsesOnlyWorldIdentityAndRebindsBeforeActivationGuard() throws Exception {
        String context = Files.readString(Path.of("src/main/java/com/minesystem/state/CompanionContext.java"));
        assertTrue(context.contains("CompanionSlots.open(configDir, key)"));
        assertFalse(context.contains("getLevelName()"), "display names cannot prove world identity");
        String mod = Files.readString(Path.of("src/main/java/com/minesystem/AisysMod.java"));
        String refresh = mod.substring(mod.indexOf("public static void refreshCompanionBinding()"),
                mod.indexOf("private static void refreshFtbImport()"));
        assertTrue(refresh.indexOf("bindChatStore(companionContext.chatStore())")
                < refresh.indexOf("if (!companionContext.isActivated())"));
        assertTrue(refresh.contains("hudAvatar.hide()"));
    }
    @Test
    void contextDetachesOldHistoryBeforeNewWorldActivationAndRestoresOnReturn(@TempDir Path dir) {
        CompanionContext context = new CompanionContext(dir.toFile());
        context.refresh("sp_old_path");
        context.activate(context.slots().active().id());
        context.chatStore().add(com.minesystem.llm.LlmClient.userMsg("old world"));
        File oldLog = context.chatStore().file();
        context.refresh("sp_new_path");
        assertFalse(context.isActivated());
        assertTrue(context.chatStore().history().isEmpty());
        assertFalse(oldLog.equals(context.chatStore().file()));
        assertFalse(context.state().firstMeetingDone());
        context.refresh("sp_old_path");
        assertTrue(context.isActivated());
        assertEquals(oldLog, context.chatStore().file());
        assertEquals(1, context.chatStore().history().size());
    }

    @Test
    void failedSlotCreationDetachesOldStateAndRetries(@TempDir Path dir) throws Exception {
        CompanionContext context = new CompanionContext(dir.toFile());
        context.refresh("sp_old");
        context.activate(context.slots().active().id());
        context.chatStore().add(com.minesystem.llm.LlmClient.userMsg("keep me"));
        Path oldLog = context.chatStore().file().toPath();
        String before = Files.readString(oldLog);
        Path blocker = dir.resolve("minesystem/saves/sp_blocked");
        Files.writeString(blocker, "directory creation blocker");
        assertTrue(context.refresh("sp_blocked"));
        assertFalse(context.isActivated());
        assertNull(context.chatStore().file());
        assertTrue(context.chatStore().history().isEmpty());
        var field = CompanionContext.class.getDeclaredField("state"); field.setAccessible(true);
        assertNull(field.get(context));
        Files.delete(blocker);
        assertTrue(context.refresh("sp_blocked"), "failed creation must remain retryable");
        assertNotNull(context.state());
        assertNotNull(context.chatStore().file());
        assertFalse(context.isActivated());
        assertEquals(before, Files.readString(oldLog));
    }
    @Test
    void lastPlayedRemainsUnknownUntilExplicitSuccessfulEnter(@TempDir Path dir) {
        CompanionSlots slots = CompanionSlots.open(dir.toFile(), "sp_enter");
        CompanionSlot slot = slots.create("fresh", "observer");
        assertEquals(0L, slot.lastPlayedAt());
        assertFalse(slots.markEntered(slot.id(), 123456L), "an unentered, non-current slot cannot get a timestamp");

        slots.activate(slot.id());
        assertEquals(0L, slot.lastPlayedAt(), "activation alone is not an explicit enter receipt");
        CompanionSlot other = slots.create("other", "observer");
        assertFalse(slots.markEntered(other.id(), 123457L), "only the explicitly entered current slot is recorded");
        assertTrue(slots.markEntered(slot.id(), 123456L));
        assertEquals(123456L, slot.lastPlayedAt());
        assertEquals(123456L, CompanionSlots.open(dir.toFile(), "sp_enter").find(slot.id()).lastPlayedAt());
    }
    @Test
    void initialSelectionPrefersMatchingCurrentSlotAndOtherwiseUsesFirstMatch(@TempDir Path dir) {
        CompanionSlots slots = CompanionSlots.open(dir.toFile(), "sp_selection");
        CompanionSlot firstObserver = slots.active();
        CompanionSlot secondObserver = slots.create("observer-2", "observer");
        CompanionSlot otherPersona = slots.create("other", "other");

        slots.activate(otherPersona.id());
        assertEquals(firstObserver.id(), slots.initialSelectionFor("observer").id(),
                "a different persona's current slot must not be selected");
        assertEquals(otherPersona.id(), slots.initialSelectionFor("other").id(),
                "the current slot is selected when it belongs to the chosen persona");
        assertEquals(otherPersona.id(), slots.active().id(), "selection must not activate or switch slots");

        slots.activate(secondObserver.id());
        assertEquals(secondObserver.id(), slots.initialSelectionFor("observer").id(),
                "the current slot wins over an earlier matching slot");
    }

}
