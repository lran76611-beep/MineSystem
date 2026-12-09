package com.minesystem.avatar;

import com.minesystem.client.NoticeFeed;
import com.minesystem.config.AisysConfig;
import com.electronwill.nightconfig.core.CommentedConfig;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.parser.HTML;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class HudNoticeLifecycleTest {
    private Document document;
    private HudNoticeDock dock;
    private String key;
    private long serial;

    @BeforeEach void setup() throws Exception {
        assertFalse(AisysConfig.SPEC.isLoaded());
        var config = CommentedConfig.inMemory();
        AisysConfig.SPEC.correct(config);
        AisysConfig.SPEC.setConfig(config);
        NoticeFeed.reset();
        NoticeFeed.heartbeat(true);
        assertTrue(NoticeFeed.goal("synthetic", "Synthetic goal", "", "owner", "goals", "synthetic", "set-1", false));
        serial = NoticeFeed.items().get(0).serial();
        key = "n:" + serial;
        NoticeFeed.pollAnnouncements();
        String path = "test/notice-lifecycle.html";
        HTML.putTemple(path, Files.readString(Path.of(
                "src/main/resources/assets/apricityui/apricity/overlays/avatar.html")));
        document = new Document(path, false);
        var parsed = HTML.create(document, path);
        assertNotNull(parsed);
        document.documentElement = parsed.documentElement();
        document.head = parsed.head();
        document.body = parsed.body();
        document.rebuildSelectorIndex();
        dock = new HudNoticeDock();
        set("unreadDirty", false); // This fixture never accesses the global card library.
        set("feed", NoticeFeed.items());
        set("feedVersion", NoticeFeed.version());
        set("playing", new HudNoticeDock.Job(List.of(key)));
    }

    @AfterEach void cleanup() {
        if (dock != null) dock.detach();
        if (document != null) document.disposeLifecycle();
        NoticeFeed.reset();
        AisysConfig.SPEC.setConfig(null);
    }

    @Test void coveringTheHudDefersPlaybackRatherThanConsumingIt() throws Exception {
        tick(true);
        assertNull(get("playing"));
        assertEquals(List.of(key), dock.waitingKeys());
        assertEquals(1, NoticeFeed.items().size());
        dock.frame(document, 100_000L);
        assertEquals(List.of(key), dock.waitingKeys());
    }

    @Test void readingTheNoticeRetiresItsActiveToast() throws Exception {
        NoticeFeed.remove(serial);
        tick(false);
        assertNull(get("playing"));
        assertTrue(dock.waitingKeys().isEmpty());
        assertFalse(dock.hasTargets());
    }

    @Test void disablingAnimationStopsCurrentToastButKeepsUnread() throws Exception {
        AisysConfig.NOTICE_ANIMATE.set(false);
        tick(true);
        assertNull(get("playing"));
        assertTrue(dock.waitingKeys().isEmpty());
        assertEquals(1, NoticeFeed.items().size());
        assertEquals("none", document.getElementById(HudNoticeDock.TOAST_ID)
                .getInlineStylePropertyValue("display"));
    }

    @Test void disablingAnimationRetiresTransientQuestNoticeWithoutUnreadMark() throws Exception {
        NoticeFeed.clear();
        assertTrue(NoticeFeed.quest("transient-q", "Transient quest", "", "owner-q", "quests"));
        NoticeFeed.pollAnnouncements();
        set("playing", null);
        set("feed", NoticeFeed.items());
        set("feedVersion", NoticeFeed.version());
        AisysConfig.NOTICE_ANIMATE.set(false);
        tick(false);
        assertTrue(NoticeFeed.items().isEmpty(), "Quest completion retires immediately when animations are off");
        assertFalse(dock.hasTargets());
    }

    private void tick(boolean quiet) {
        Document.runWithContext(document, () ->
                dock.tick(document, "corner-bottom-right", false, quiet, false, 10_000L));
    }

    private void set(String name, Object value) throws Exception {
        var field = HudNoticeDock.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(dock, value);
    }

    private Object get(String name) throws Exception {
        var field = HudNoticeDock.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(dock);
    }
}
