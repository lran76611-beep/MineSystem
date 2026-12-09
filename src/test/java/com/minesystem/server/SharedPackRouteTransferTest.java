package com.minesystem.server;

import com.minesystem.client.ClientSharedPackRoutes;
import com.minesystem.goals.BaseGoal;
import com.minesystem.goals.GoalProgress;
import com.minesystem.goals.GoalRegistry;
import com.minesystem.goals.GoalSet;
import com.minesystem.goals.PackRouteDraft;
import com.minesystem.goals.PackRouteStore;
import com.minesystem.goals.PackRouteTool;
import com.minesystem.net.ClientRouteSharePacket;
import com.minesystem.net.RouteTransferAssembler;
import com.minesystem.net.ServerSharedRoutePacket;
import com.minesystem.state.CompanionState;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Dedicated server shared pack-route cache (Option 1B), C2S/S2C <= 16,000-byte chunked UTF-8
 * transport, client PackRouteStore adoption, client locale enrichment, and server class safety.
 */
class SharedPackRouteTransferTest {

    private static final int VANILLA_C2S_CUSTOM_PAYLOAD_LIMIT = 32_767;

    @AfterEach
    void cleanup() {
        PackRouteTool.setRouteShareListener(null);
        ClientSharedPackRoutes.reset();
        GoalRegistry.clearInjected();
    }

    private static GoalSet sampleSet(String extraNodeId) {
        GoalSet set = new GoalSet();
        set.id = "ftb";
        set.title = "FTB 任务";
        set.chapters.add(new GoalSet.Chapter("c1", "第一章", 0));
        BaseGoal g1 = new BaseGoal();
        g1.id = "c1:g1";
        g1.chapter = "c1";
        g1.title = "收集原木";
        g1.ftbQuestId = "1001";
        set.nodes.add(g1);
        if (extraNodeId != null) {
            BaseGoal g2 = new BaseGoal();
            g2.id = extraNodeId;
            g2.chapter = "c1";
            g2.title = "进阶机器";
            g2.ftbQuestId = "1002";
            g2.requires.add("c1:g1");
            set.nodes.add(g2);
        }
        return set;
    }

    private static String largeChineseRoute() {
        // ~18,000 Chinese chars => ~54,000 UTF-8 bytes (> 45,000 UTF-8 bytes, well above 32,767 vanilla C2S cap,
        // and <= PackRouteDraft.MAX_RENDERED_SUMMARY = 60,000 chars).
        String section = "【阶段推进与关键瓶颈解析】需要先建造焦炉与高炉产钢，再通过安山合金与动力构件搭建自动化产线，核实配方后推进主线。\n";
        StringBuilder sb = new StringBuilder(20_000);
        while (sb.toString().getBytes(StandardCharsets.UTF_8).length < 48_000) {
            sb.append(section);
        }
        return sb.toString().strip();
    }

    @Test
    void overFortyFiveKilobyteChineseRouteFragmentsUnder16kC2SAndS2CAndFirstValidWins(@TempDir Path temp) throws Exception {
        GoalSet serverSet = sampleSet(null);
        String fingerprint = PackRouteTool.fingerprint(serverSet);
        String chineseSummary = largeChineseRoute();
        int utf8Bytes = chineseSummary.getBytes(StandardCharsets.UTF_8).length;
        assertTrue(utf8Bytes > 45_000, "precondition: Chinese route exceeds 45,000 UTF-8 bytes (" + utf8Bytes + ")");
        assertTrue(chineseSummary.length() <= PackRouteDraft.MAX_RENDERED_SUMMARY);

        // 1. Player A finishes route analysis and uploads C2S chunks.
        List<ClientRouteSharePacket> c2sChunks = new ArrayList<>();
        assertTrue(ClientSharedPackRoutes.uploadIfNeeded("ftb", fingerprint, chineseSummary, true, c2sChunks::add));
        assertTrue(c2sChunks.size() >= 3, "must fragment >45 KB UTF-8 route into <=16,000-byte chunks");

        RouteTransferAssembler serverAssembler = new RouteTransferAssembler();
        List<ClientRouteSharePacket> shuffledC2S = new ArrayList<>(c2sChunks);
        Collections.reverse(shuffledC2S);

        RouteTransferAssembler.CompletedRoute uploaded = null;
        for (ClientRouteSharePacket chunk : shuffledC2S) {
            assertTrue(chunk.part().length <= 16_000, "each C2S chunk payload must be <= 16,000 bytes");
            FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
            try {
                ClientRouteSharePacket.encode(chunk, buf);
                assertTrue(buf.readableBytes() < VANILLA_C2S_CUSTOM_PAYLOAD_LIMIT,
                        "encoded C2S packet must fit well inside vanilla 32,767-byte limit");
                ClientRouteSharePacket decoded = ClientRouteSharePacket.decode(buf);
                assertEquals(0, buf.readableBytes());
                RouteTransferAssembler.CompletedRoute res = serverAssembler.accept(
                        decoded.transfer(), decoded.goalSetId(), decoded.fingerprint(),
                        decoded.index(), decoded.total(), decoded.part(), decoded.totalBytes());
                if (res != null) uploaded = res;
            } finally {
                buf.release();
            }
        }
        assertNotNull(uploaded, "server assembler must reconstruct the whole Chinese route");
        assertEquals(chineseSummary, uploaded.summary());

        // 2. Server store validates fingerprint, persists, and enforces first-valid-wins.
        File storeFile = temp.resolve("shared-pack-routes.json").toFile();
        SharedPackRouteStore serverStore = new SharedPackRouteStore(storeFile);
        assertFalse(serverStore.acceptUpload(serverSet, "ftb", "wrong-fingerprint", chineseSummary),
                "mismatched fingerprint must be rejected");
        assertFalse(serverStore.acceptUpload(serverSet, "unknown-set", fingerprint, chineseSummary),
                "mismatched goalSetId must be rejected");
        assertFalse(serverStore.acceptUpload(serverSet, "ftb", fingerprint, "   "),
                "blank summary must be rejected");

        assertTrue(serverStore.acceptUpload(serverSet, uploaded.goalSetId(), uploaded.fingerprint(), uploaded.summary()),
                "first valid route for (goalSetId, fingerprint) is accepted");
        assertFalse(serverStore.acceptUpload(serverSet, "ftb", fingerprint, "另一位玩家稍后上传的重复路线"),
                "duplicate upload for same fingerprint must be ignored (first-valid-wins)");
        assertEquals(chineseSummary, serverStore.getMatching(serverSet).summary());

        // Reloading from disk keeps the persisted route across server restarts.
        SharedPackRouteStore reloadedStore = new SharedPackRouteStore(storeFile);
        assertNotNull(reloadedStore.getMatching(serverSet));
        assertEquals(chineseSummary, reloadedStore.getMatching(serverSet).summary());

        // When quests change on the server (new fingerprint), a new route replaces the stale one.
        GoalSet updatedServerSet = sampleSet("c1:g2");
        assertNull(reloadedStore.getMatching(updatedServerSet), "old route does not match changed quest graph");
        String updatedFp = PackRouteTool.fingerprint(updatedServerSet);
        assertTrue(reloadedStore.acceptUpload(updatedServerSet, "ftb", updatedFp, "更新任务图后的新路线摘要"));
        assertEquals("更新任务图后的新路线摘要", reloadedStore.getMatching(updatedServerSet).summary());

        // 3. Server broadcasts S2C chunks <= 16,000 bytes to Player B, who adopts it into PackRouteStore!
        List<ServerSharedRoutePacket> s2cChunks = ServerSharedRoutePacket.split("ftb", fingerprint, chineseSummary);
        assertTrue(s2cChunks.size() >= 3);
        for (ServerSharedRoutePacket chunk : s2cChunks) {
            assertTrue(chunk.part().length <= 16_000, "each S2C chunk payload must be <= 16,000 bytes");
            FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
            try {
                ServerSharedRoutePacket.encode(chunk, buf);
                ServerSharedRoutePacket decoded = ServerSharedRoutePacket.decode(buf);
                assertEquals(0, buf.readableBytes());
                ClientSharedPackRoutes.accept(decoded);
            } finally {
                buf.release();
            }
        }

        // Player B already holds the server's copy, so uploadIfNeeded will NOT re-upload it!
        List<ClientRouteSharePacket> redundant = new ArrayList<>();
        assertFalse(ClientSharedPackRoutes.uploadIfNeeded("ftb", fingerprint, chineseSummary, true, redundant::add),
                "client must not re-upload a route that matches the server's cached copy");
        assertTrue(redundant.isEmpty());

        // Player B activates a fresh CompanionState -> adopts shared route without LLM analysis!
        CompanionState playerB = CompanionState.load(temp.resolve("slot-b").toFile());
        playerB.setGoals(new GoalProgress("ftb"));
        assertTrue(ClientSharedPackRoutes.applyToState(playerB, serverSet));
        PackRouteStore.Snapshot adopted = PackRouteTool.store(playerB).snapshot();
        assertEquals(fingerprint, adopted.fingerprint());
        assertEquals(chineseSummary, adopted.summary());

        // Calling applyToState again on an already-matching local route does NOT overwrite or bump revision!
        assertFalse(ClientSharedPackRoutes.applyToState(playerB, serverSet));
        assertEquals(adopted.revision(), PackRouteTool.store(playerB).snapshot().revision());

        // A paused local route is NEVER overwritten by server shared route!
        CompanionState pausedPlayer = CompanionState.load(temp.resolve("slot-paused").toFile());
        pausedPlayer.setGoals(new GoalProgress("ftb"));
        PackRouteStore pausedStore = PackRouteTool.store(pausedPlayer);
        assertTrue(pausedStore.update(pausedStore.snapshot().revision(), "", "", true));
        assertFalse(ClientSharedPackRoutes.applyToState(pausedPlayer, serverSet),
                "paused local PackRouteStore must never be overwritten");
        assertTrue(pausedStore.snapshot().paused());
        assertEquals("", pausedStore.snapshot().summary());
    }

    @Test
    void clientLocaleEnrichmentLocalizesInjectedTitlesWithoutChangingFingerprint() {
        String rawJson = "{\"id\":\"ftb\",\"title\":\"FTB\","
                + "\"chapters\":[{\"id\":\"c1\",\"title\":\"{chapter.c1.title}\",\"order\":0},"
                + "{\"id\":\"c2\",\"title\":\"chapter.c2.title\",\"order\":1}],"
                + "\"nodes\":["
                + "{\"id\":\"c1:g1\",\"chapter\":\"c1\",\"title\":\"{quest.1001.title}\",\"ftbQuestId\":\"1001\"},"
                + "{\"id\":\"c1:g2\",\"chapter\":\"c1\",\"title\":\"item.create.andesite_alloy\",\"ftbQuestId\":\"1002\"},"
                + "{\"id\":\"c2:g3\",\"chapter\":\"c2\",\"title\":\"create:brass_ingot ×4\",\"ftbQuestId\":\"1003\"}"
                + "]}";

        GoalSet unenriched = new com.google.gson.Gson().fromJson(rawJson, GoalSet.class);
        String serverFingerprint = PackRouteTool.fingerprint(unenriched);

        Map<String, String> lang = Map.of(
                "chapter.c1.title", "蒸汽时代",
                "chapter.c2.title", "黄铜自动化",
                "quest.1001.title", "第一台锅炉",
                "item.create.andesite_alloy", "安山合金"
        );
        Map<String, String> items = Map.of(
                "create:brass_ingot", "黄铜锭"
        );

        GoalRegistry.inject(Map.of("ftb.json", rawJson), lang::get, items::get);
        GoalSet enriched = GoalRegistry.all().get("ftb");
        assertNotNull(enriched);
        assertEquals("蒸汽时代", enriched.chapter("c1").title);
        assertEquals("黄铜自动化", enriched.chapter("c2").title);
        assertEquals("第一台锅炉", enriched.node("c1:g1").title);
        assertEquals("安山合金", enriched.node("c1:g2").title);
        assertEquals("黄铜锭 ×4", enriched.node("c2:g3").title);
        assertEquals(serverFingerprint, PackRouteTool.fingerprint(enriched),
                "client locale enrichment must NEVER alter PackRouteTool.fingerprint(GoalSet)");
    }

    @Test
    void packRouteFinishTriggersRouteShareListenerWhenSaved(@TempDir Path temp) throws Exception {
        GoalSet set = sampleSet(null);
        GoalRegistry.inject(Map.of("ftb.json", set.toJson().toString()));
        CompanionState state = CompanionState.load(temp.resolve("slot-finish").toFile());
        state.setGoals(new GoalProgress("ftb"));

        String[] captured = new String[3];
        PackRouteTool.setRouteShareListener((owner, goalSetId, fp, summary) -> {
            captured[0] = goalSetId;
            captured[1] = fp;
            captured[2] = summary;
        });

        PackRouteAnalyzerInvokeHelper.completeMinimalAnalysis(state);
        assertEquals("ftb", captured[0]);
        assertEquals(PackRouteTool.fingerprint(set), captured[1]);
        assertNotNull(captured[2]);
        assertFalse(captured[2].isBlank());
    }

    private static final class PackRouteAnalyzerInvokeHelper {
        static void completeMinimalAnalysis(CompanionState state) {
            PackRouteTool tool = new PackRouteTool();
            PackRouteTool.withAnalysisSession(() -> {
                com.google.gson.JsonObject begin = new com.google.gson.JsonObject();
                begin.addProperty("action", "begin");
                String began = PackRouteTool.withTurnState(state, () -> true, () -> tool.execute(begin));
                int idx = began.indexOf("analysis_token=");
                String token = began.substring(idx + "analysis_token=".length(), began.indexOf(';', idx));

                com.google.gson.JsonObject inspect = new com.google.gson.JsonObject();
                inspect.addProperty("action", "inspect");
                inspect.addProperty("analysis_token", token);
                inspect.addProperty("chapter", "c1");
                PackRouteTool.withTurnState(state, () -> true, () -> tool.execute(inspect));

                com.google.gson.JsonObject writeChapter = new com.google.gson.JsonObject();
                writeChapter.addProperty("action", "write_chapter");
                writeChapter.addProperty("analysis_token", token);
                writeChapter.addProperty("chapter", "c1");
                writeChapter.addProperty("role", "主线");
                writeChapter.addProperty("role_reason", "开局主线章节，提供基础原木");
                writeChapter.add("prerequisite_ids", new com.google.gson.JsonArray());
                writeChapter.addProperty("prerequisites", "无：这是起始章节无需前置");
                com.google.gson.JsonArray milestones = new com.google.gson.JsonArray();
                milestones.add("c1:g1");
                writeChapter.add("milestones", milestones);
                writeChapter.addProperty("unlocks", "解锁基础木材加工与工作台");
                writeChapter.addProperty("difficulties", "无：原版徒手砍树即可完成");
                PackRouteTool.withTurnState(state, () -> true, () -> tool.execute(writeChapter));

                com.google.gson.JsonObject writeOverview = new com.google.gson.JsonObject();
                writeOverview.addProperty("action", "write_overview");
                writeOverview.addProperty("analysis_token", token);
                writeOverview.addProperty("overview", "轻量级原版测试整合包路线概况说明");
                com.google.gson.JsonArray stages = new com.google.gson.JsonArray();
                com.google.gson.JsonObject stage = new com.google.gson.JsonObject();
                stage.addProperty("name", "起步阶段");
                com.google.gson.JsonArray chs = new com.google.gson.JsonArray();
                chs.add("c1");
                stage.add("chapters", chs);
                stage.addProperty("end_goal", "c1:g1");
                stage.addProperty("note", "完成原木收集进入下一阶段");
                stages.add(stage);
                writeOverview.add("stages", stages);
                com.google.gson.JsonArray mainPath = new com.google.gson.JsonArray();
                mainPath.add("c1:g1");
                writeOverview.add("main_path", mainPath);
                writeOverview.addProperty("main_path_note", "先完成原木采集即可打通起步主线");
                writeOverview.addProperty("opening", "出生后直接砍伐橡木获取原木方块");
                writeOverview.addProperty("bottlenecks", "无：测试图仅含原木收集无机器瓶颈");
                writeOverview.addProperty("optional", "无：测试图没有额外支线章节内容");
                writeOverview.addProperty("risks", "无：白天砍树注意周围敌对生物即可");
                PackRouteTool.withTurnState(state, () -> true, () -> tool.execute(writeOverview));

                com.google.gson.JsonObject finish = new com.google.gson.JsonObject();
                finish.addProperty("action", "finish");
                finish.addProperty("analysis_token", token);
                String finished = PackRouteTool.withTurnState(state, () -> true, () -> tool.execute(finish));
                assertTrue(finished.startsWith("Pack route finished and saved"), finished);
                return null;
            });
        }
    }

    @Test
    void allServerClassesAreFreeOfClientReferences() throws Exception {
        Path serverDir = Path.of("src/main/java/com/minesystem/server");
        List<String> offenders = new ArrayList<>();
        try (var stream = Files.list(serverDir)) {
            for (Path file : stream.filter(p -> p.toString().endsWith(".java")).toList()) {
                for (String line : Files.readString(file, StandardCharsets.UTF_8).split("\n")) {
                    String code = line.split("//")[0].trim();
                    if (code.isEmpty() || code.startsWith("*") || code.startsWith("/*")) continue;
                    if (code.contains("com.minesystem.client")
                            || code.contains("net.minecraft.client")
                            || code.contains("@OnlyIn")) {
                        offenders.add(file.getFileName() + ": " + code);
                    }
                }
            }
        }
        assertTrue(offenders.isEmpty(), "server package must never reference client types: " + offenders);
    }
}
