package com.minesystem.agent;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PlanningLookupGuardTest {
    @Test void canonicalKeysIgnorePropertyOrderWhitespaceCaseAndUnrelatedArguments() {
        PlanningLookupGuard guard = new PlanningLookupGuard();
        JsonObject first = JsonParser.parseString("{\"query\":\"  Nether   Portal \",\"offset\":0,\"limit\":40,\"unused\":1}").getAsJsonObject();
        JsonObject reordered = JsonParser.parseString("{\"ignored\":true,\"limit\":400,\"offset\":0,\"query\":\"nether portal\"}").getAsJsonObject();
        assertTrue(guard.before("wiki_query", first).allowed());
        assertFalse(guard.after("wiki_query", "Nether Portal\\nA confirmed summary."));
        var repeated = guard.before("wiki_query", reordered);
        assertFalse(repeated.allowed());
        assertTrue(repeated.message().contains("不要重复"));
    }

    @Test void changedPageTypeOffsetAndEffectiveLimitRemainAvailable() {
        PlanningLookupGuard guard = new PlanningLookupGuard();
        assertTrue(guard.before("wiki_query", wiki("iron golem", 0, 12)).allowed());
        assertFalse(guard.after("wiki_query", "Iron Golem\\nPage 1."));
        assertTrue(guard.before("wiki_query", wiki("iron golem", 500, 12)).allowed());
        assertFalse(guard.after("wiki_query", "Iron Golem\\nPage 2."));
        assertTrue(guard.before("wiki_query", wiki("iron golem", 500, 24)).allowed());
        assertFalse(guard.after("wiki_query", "Iron Golem\\nPage 3."));

        JsonObject modIndex = JsonParser.parseString("{\"mod\":\"Twilight   Forest\",\"type\":4,\"offset\":0}").getAsJsonObject();
        assertTrue(guard.before("mcmod_query", modIndex).allowed());
        assertFalse(guard.after("mcmod_query", "Entries"));
        JsonObject otherType = JsonParser.parseString("{\"type\":5,\"mod\":\"twilight forest\",\"offset\":0}").getAsJsonObject();
        assertTrue(guard.before("mcmod_query", otherType).allowed());
        assertFalse(guard.after("mcmod_query", "Entries"));
        JsonObject page = JsonParser.parseString("{\"page\":12345,\"mod\":\"ignored\",\"type\":4}").getAsJsonObject();
        assertTrue(guard.before("mcmod_query", page).allowed());
    }

    @Test void duplicateOrEmptyErrorAndNoResultLookupsStopAfterThreeNoProgressCalls() {
        PlanningLookupGuard duplicate = new PlanningLookupGuard();
        JsonObject query = wiki("warden", 0, 12);
        assertTrue(duplicate.before("wiki_query", query).allowed());
        assertFalse(duplicate.after("wiki_query", "Warden\\nConfirmed article."));
        assertFalse(duplicate.before("wiki_query", query).allowed());
        assertFalse(duplicate.before("wiki_query", query).allowed());
        var terminalDuplicate = duplicate.before("wiki_query", query);
        assertFalse(terminalDuplicate.allowed());
        assertTrue(duplicate.stopped());
        assertEquals(PlanningLookupGuard.NO_PROGRESS, PlanningLookupGuard.terminationMessage());
        assertFalse(duplicate.before("wiki_query", wiki("different", 0, 12)).allowed());

        for (String[] results : new String[][]{
                {"", "Error: wiki request timed out.", "No wiki page found for 'unknown'."},
                {"Error: MC百科 search failed (network).", "No MC百科 results for 'thing'.", "Wiki page 'Thing' has no summary. URL: irrelevant"},
                {"No mod found on MC百科 for 'missing'.", "No entries of type 4 for this mod.", "Error: no readable page at item id 12."}
        }) {
            PlanningLookupGuard guard = new PlanningLookupGuard();
            String[] names = {"wiki_query", "wiki_query", "wiki_query"};
            if (results[0].contains("MC百科")) names = new String[]{"mcmod_query", "mcmod_query", "wiki_query"};
            if (results[0].startsWith("No mod")) names = new String[]{"mcmod_query", "mcmod_query", "mcmod_query"};
            boolean stopped = false;
            for (int i = 0; i < results.length; i++) {
                String name = names[i];
                String key = "distinct-" + i;
                assertTrue(guard.before(name, name.equals("wiki_query") ? wiki(key, 0, 12)
                        : JsonParser.parseString("{\"search\":\"" + key + "\"}").getAsJsonObject()).allowed());
                stopped = guard.after(name, results[i]);
            }
            assertTrue(stopped);
        }
    }

    @Test void productivePaginationHasNoArbitraryRoundCapAndGuardStateIsPerTurn() {
        PlanningLookupGuard firstTurn = new PlanningLookupGuard();
        for (int page = 0; page < 24; page++) {
            assertTrue(firstTurn.before("wiki_query", wiki("mod guide", page * 4000, 40)).allowed());
            assertFalse(firstTurn.after("wiki_query", "Mod Guide\\nUseful information for page " + page));
        }
        assertFalse(firstTurn.stopped());
        PlanningLookupGuard nextTurn = new PlanningLookupGuard();
        assertTrue(nextTurn.before("wiki_query", wiki("mod guide", 0, 40)).allowed());
    }

    @Test void privateAnalysisPolicyDoesNotAcquireAutomaticEncyclopediaOrCardPermissions() {
        for (String name : new String[]{"wiki_query", "mcmod_query", "find_cards", "make_card", "show_card", "track_quest"})
            assertFalse(PackAnalysisPolicy.permits(name, new JsonObject()), name);
        assertTrue(PackAnalysisPolicy.permits("pack_route", JsonParser.parseString("{\"action\":\"read\"}").getAsJsonObject()));
    }

    private static JsonObject wiki(String query, int offset, int limit) {
        return JsonParser.parseString("{\"query\":\"" + query + "\",\"offset\":" + offset + ",\"limit\":" + limit + "}").getAsJsonObject();
    }
}
