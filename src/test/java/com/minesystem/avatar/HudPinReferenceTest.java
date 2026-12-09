package com.minesystem.avatar;

import com.minesystem.chat.reference.ChatReference;
import com.minesystem.chat.reference.ChatReferences;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The phone shows the player's words and what they referenced, and keeps its height (docs/HANDOFF_0_15_149.md). */
class HudPinReferenceTest {
    @Test void aMessageWithAReferenceShowsTheWordsAndTheLabelNotTheDataBlock() {
        ChatReference quest = ChatReference.of(ChatReference.Kind.QUEST, "q_3c5ec3e7", "ftb",
                "翻开任务书：欢迎来到CTNH", "先认识这个整合包");
        JsonObject message = ChatReferences.userMessage("这个任务的第一步到底是做什么", List.of(quest));
        assertTrue(message.get("content").getAsString().contains("参考数据"), "the model still gets the block");
        List<HudPinData.Message> shown = HudPinData.recentMessages(List.of(message));
        assertEquals(1, shown.size());
        assertEquals("这个任务的第一步到底是做什么 〔翻开任务书：欢迎来到CTNH〕", shown.get(0).text());

        JsonObject only = ChatReferences.userMessage("", List.of(quest));
        assertEquals("〔翻开任务书：欢迎来到CTNH〕", HudPinData.recentMessages(List.of(only)).get(0).text());
    }

    @Test void thePhonesMessageListTakesUpTheHeldHeight() throws Exception {
        String html = Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/overlays/avatar.html"));
        assertTrue(html.contains(".ph-body { display: flex; flex: 1 0 auto;"), "the body fills a held phone");
        assertTrue(html.contains(".hud-pin-list { display: flex; flex: 1 0 auto; flex-direction: column; justify-content: flex-start;"),
                "the list takes the slack and starts messages immediately at the top");
        String hud = Files.readString(Path.of("src/main/java/com/minesystem/avatar/HudAvatar.java"));
        assertTrue(hud.contains("holdPinHeight(current);")
                && hud.contains("inline(pin, \"min-height\", pinHeldHeight > 0 ? px(pinHeldHeight) : \"0px\");"));
    }
}
