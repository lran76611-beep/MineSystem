package com.minesystem.world;

import com.minesystem.activity.ActivityTimeline;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class PlayerStatusToolTest {

    @Test
    void schemaDeclaresOptionalSectionAndJournalLimit() {
        PlayerStatusTool tool = new PlayerStatusTool();
        assertEquals("player_status", tool.name());
        assertTrue(tool.description().contains("list_inventory"), tool.description());
        assertFalse(tool.description().isBlank());

        JsonObject schema = tool.parametersSchema();
        assertEquals("object", schema.get("type").getAsString());
        assertFalse(schema.has("required"), "all parameters must be optional");

        JsonObject props = schema.getAsJsonObject("properties");
        assertNotNull(props);
        assertTrue(props.has("section"));
        assertTrue(props.has("journal_limit"));

        JsonObject section = props.getAsJsonObject("section");
        assertEquals("string", section.get("type").getAsString());
        JsonArray allowed = section.getAsJsonArray("enum");
        assertNotNull(allowed);
        List<String> values = new ArrayList<>();
        allowed.forEach(e -> values.add(e.getAsString()));
        assertEquals(List.of("all", "now", "activity", "journal"), values);

        JsonObject limit = props.getAsJsonObject("journal_limit");
        assertEquals("integer", limit.get("type").getAsString());
        assertEquals(1, limit.get("minimum").getAsInt());
        assertEquals(20, limit.get("maximum").getAsInt());
    }

    @Test
    void allSectionCombinesNowActivityAndJournalWithDefaultLimitEight() {
        AtomicInteger requestedLimit = new AtomicInteger(-1);
        PlayerStatusTool tool = new PlayerStatusTool(
                () -> "现在是傍晚（第 4 天），下雨，群系 森林\n玩家在主世界（X 32 Y 68 Z -15）\n手持：火把×16",
                () -> "生命 18/20，饥饿 15/20，护甲 12，经验等级 9\n光照：方块 11 / 天空 14\n状态效果：夜视（45s）\n快捷栏：[1*] 火把×16，[2] 铁镐×1",
                () -> "## 最近 30 分钟\n- 刚才到现在 · 主世界 · 森林｜(32, 68, -15)\n  破坏 煤矿石 ×6",
                limit -> {
                    requestedLimit.set(limit);
                    List<String> lines = new ArrayList<>();
                    for (int i = 1; i <= limit; i++) lines.add("记录项-" + i);
                    return lines;
                });

        String result = tool.execute(new JsonObject());
        assertEquals(8, requestedLimit.get(), "default journal_limit must be 8");
        assertTrue(result.contains("玩家在主世界（X 32 Y 68 Z -15）"), result);
        assertTrue(result.contains("生命 18/20"), result);
        assertTrue(result.contains("状态效果：夜视（45s）"), result);
        assertTrue(result.contains("快捷栏：[1*] 火把×16"), result);
        assertTrue(result.contains("破坏 煤矿石 ×6"), result);
        assertTrue(result.contains("记录项-1") && result.contains("记录项-8"), result);

        assertEquals(result, tool.execute(null), "null args behave identically to default 'all'");
    }

    @Test
    void individualSectionsQueryOnlyTheirSuppliersAndCapActivity() {
        AtomicInteger worldCalls = new AtomicInteger();
        AtomicInteger extraCalls = new AtomicInteger();
        AtomicInteger activityCalls = new AtomicInteger();
        AtomicInteger journalCalls = new AtomicInteger();

        String longActivity = ActivityTimeline.RECENT_HEADER + "\n"
                + ("- 9–8 分钟前 · 主世界 · 平原｜(0, 64, 0)\n  破坏 石头 ×3\n").repeat(80);

        PlayerStatusTool tool = new PlayerStatusTool(
                () -> {
                    worldCalls.incrementAndGet();
                    return "现在是清晨（第 2 天），无降水";
                },
                () -> {
                    extraCalls.incrementAndGet();
                    return "生命 20/20，饥饿 20/20，护甲 0，经验等级 3";
                },
                () -> {
                    activityCalls.incrementAndGet();
                    return longActivity;
                },
                limit -> {
                    journalCalls.incrementAndGet();
                    return List.of("首次抵达 村庄", "首次合成 铁镐", "首次进入 下界").subList(0, Math.min(3, limit));
                });

        JsonObject nowArgs = new JsonObject();
        nowArgs.addProperty("section", "now");
        String nowOut = tool.execute(nowArgs);
        assertEquals(1, worldCalls.get());
        assertEquals(1, extraCalls.get());
        assertEquals(0, activityCalls.get());
        assertEquals(0, journalCalls.get());
        assertTrue(nowOut.contains("现在是清晨") && nowOut.contains("生命 20/20"), nowOut);
        assertFalse(nowOut.contains("破坏 石头") || nowOut.contains("首次抵达"), nowOut);

        JsonObject actArgs = new JsonObject();
        actArgs.addProperty("section", "activity");
        String actOut = tool.execute(actArgs);
        assertEquals(1, worldCalls.get());
        assertEquals(1, activityCalls.get());
        assertEquals(0, journalCalls.get());
        assertTrue(actOut.contains("破坏 石头"), actOut);
        assertTrue(actOut.codePointCount(0, actOut.length()) <= 1250, "activity section must stay bounded: " + actOut.length());

        JsonObject journalArgs = new JsonObject();
        journalArgs.addProperty("section", "journal");
        journalArgs.addProperty("journal_limit", 2);
        String journalOut = tool.execute(journalArgs);
        assertEquals(1, worldCalls.get());
        assertEquals(1, activityCalls.get());
        assertEquals(1, journalCalls.get());
        assertTrue(journalOut.contains("首次抵达 村庄") && journalOut.contains("首次合成 铁镐"), journalOut);
        assertFalse(journalOut.contains("首次进入 下界"), journalOut);
    }

    @Test
    void journalLimitClampsBetweenOneAndTwenty() {
        AtomicInteger seen = new AtomicInteger();
        PlayerStatusTool tool = new PlayerStatusTool(
                () -> "",
                () -> "",
                () -> "",
                limit -> {
                    seen.set(limit);
                    return List.of("事件-" + limit);
                });

        JsonObject low = new JsonObject();
        low.addProperty("section", "journal");
        low.addProperty("journal_limit", -5);
        tool.execute(low);
        assertEquals(1, seen.get());

        JsonObject zero = new JsonObject();
        zero.addProperty("section", "journal");
        zero.addProperty("journal_limit", 0);
        tool.execute(zero);
        assertEquals(1, seen.get());

        JsonObject high = new JsonObject();
        high.addProperty("section", "journal");
        high.addProperty("journal_limit", 99);
        tool.execute(high);
        assertEquals(20, seen.get());

        JsonObject malformed = new JsonObject();
        malformed.addProperty("section", "journal");
        malformed.addProperty("journal_limit", "not-an-int");
        tool.execute(malformed);
        assertEquals(8, seen.get());
    }

    @Test
    void emptySnapshotsAndHeadlessDefaultConstructorDoNotCrash() {
        PlayerStatusTool empty = new PlayerStatusTool(() -> "", () -> null, () -> "   ", limit -> List.of());
        String allEmpty = empty.execute(new JsonObject());
        assertFalse(allEmpty.isBlank());
        assertFalse(allEmpty.startsWith("Error:"));
        assertTrue(allEmpty.contains("无可用") || allEmpty.contains("暂无"), allEmpty);

        String headless = assertDoesNotThrow(() -> new PlayerStatusTool().execute(new JsonObject()));
        assertNotNull(headless);
        assertFalse(headless.isBlank());

        JsonObject unknown = new JsonObject();
        unknown.addProperty("section", "bogus");
        String err = empty.execute(unknown);
        assertTrue(err.startsWith("Error:"), err);
    }
}
