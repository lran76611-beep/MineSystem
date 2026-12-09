package com.minesystem.agent;

import com.minesystem.chat.ChatStore;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LegacySituationContextTest {
    private static final String LEGACY = "# 此刻的处境\n第 15 天，下雨\n\n# 到此刻为止的进展\n"
            + "- old-goal：过时的目标详情与条件\n".repeat(500)
            + "\n# 你记录下的事\n用户说喜欢下雨\n# 故事线\n已经交付的故事内容";

    @Test void legacyCatalogIsOmittedOnlyOnSendAndOtherStateSurvives() {
        JsonObject stored = ChatStore.situationMsg(LEGACY);
        String sent = ChatStore.forModel(stored).get("content").getAsString();
        assertEquals(LEGACY, stored.get("content").getAsString(), "never rewrite saved history");
        assertTrue(sent.contains("第 15 天，下雨"));
        assertTrue(sent.contains("用户说喜欢下雨"));
        assertTrue(sent.contains("已经交付的故事内容"));
        assertTrue(sent.contains("query_goals"));
        assertFalse(sent.contains("old-goal"));
        assertTrue(sent.length() < 220, "old record must stay small: " + sent.length());
        assertEquals(sent, ChatStore.forModel(stored).get("content").getAsString(),
                "unchanging historical bytes preserve prefix cache");

        String summary = AgentLoop.renderForSummary(List.of(stored), "");
        assertTrue(summary.contains("用户说喜欢下雨"));
        assertTrue(summary.contains("已经交付的故事内容"));
        assertFalse(summary.contains("old-goal"), "summary request must not echo 500 old goals");
        assertTrue(summary.length() < 300);
    }

    @Test void freshPreviewsAndOrdinaryUserMessagesStayUnchanged() {
        String shortSituation = "# 此刻的处境\n清晨\n# 到此刻为止的进展\n进度：10%\n- id：目标名称";
        assertEquals(shortSituation, ChatStore.forModel(ChatStore.situationMsg(shortSituation))
                .get("content").getAsString());
        JsonObject user = new JsonObject();
        user.addProperty("role", "user");
        user.addProperty("content", LEGACY);
        assertEquals(LEGACY, ChatStore.forModel(user).get("content").getAsString(),
                "a real user message is never rewritten");
    }
}
