package com.minesystem.client.ui;

import com.minesystem.knowledge.CardStore;
import com.minesystem.knowledge.KnowledgeCard;
import com.sighs.apricityui.init.Document;
import com.sighs.apricityui.init.Element;
import com.sighs.apricityui.parser.CSS;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

/** Exercises the actual card page's generated controls and state transitions without a game client. */
class AisysCardsUiTest {

    @TempDir Path temp;
    private Document document;
    private String askedId;
    private String askedDraft;
    private String sharedId;
    private int deleteCalls;
    private int shareCalls;
    private Consumer<Boolean> shareCompletion;
    private boolean shareResult = true;
    private boolean deleteResult = true;
    private net.minecraft.locale.Language previousLanguage;

    @BeforeEach
    void prepare() throws Exception {
        previousLanguage = net.minecraft.locale.Language.getInstance();
        var translations = com.google.gson.JsonParser.parseString(Files.readString(
                Path.of("src/main/resources/assets/minesystem/lang/en_us.json"))).getAsJsonObject();
        net.minecraft.locale.Language.inject(new net.minecraft.locale.Language() {
            @Override public String getOrDefault(String key) { return getOrDefault(key, key); }
            @Override public String getOrDefault(String key, String fallback) {
                return translations.has(key) ? translations.get(key).getAsString() : fallback;
            }
            @Override public boolean has(String key) { return translations.has(key); }
            @Override public boolean isDefaultRightToLeft() { return false; }
            @Override public net.minecraft.util.FormattedCharSequence getVisualOrder(net.minecraft.network.chat.FormattedText text) {
                return net.minecraft.util.FormattedCharSequence.forward(text.getString(), net.minecraft.network.chat.Style.EMPTY);
            }
        });
        CardStore.init(temp.resolve("cards").toFile());
        AisysCardsUi.clearTags();
        AisysCardsUi.setQuery("");
        AisysCardsUi.select("__test_reset__");
        AisysCardsUi.select(null);
        document = ScreenThemeDomTest.parsedPage("cards", 854);
        CSS.readCSS(Files.readString(Path.of("src/main/resources/assets/apricityui/apricity/aisys/opus-cards.css")),
                document.CSSCache, "test://opus-cards.css");
        document.rebuildSelectorIndex();
        try (var context = Document.withContext(document)) {
            AisysCardsUi.bindControls(document);
        }
        AisysCardsUi.setActions(new AisysCardsUi.Actions() {
            @Override
            public boolean ask(KnowledgeCard card) {
                askedId = card.id;
                askedDraft = AisysCardsUi.askQuestion(card);
                return true;
            }

            @Override
            public boolean share(KnowledgeCard card, Consumer<Boolean> completion) {
                shareCalls++;
                sharedId = card.id;
                shareCompletion = completion;
                return shareResult;
            }

            @Override
            public boolean delete(String cardId) {
                deleteCalls++;
                return deleteResult && CardStore.delete(cardId);
            }
        });
        AisysCardsUi.onRepaint(this::render);
        render();
    }

    @AfterEach
    void clean() {
        if (previousLanguage != null) net.minecraft.locale.Language.inject(previousLanguage);
        if (document != null) AisysCardsUi.stopDetailReveal(document);
        if (document != null && !document.isDisposed()) document.disposeLifecycle();
        AisysCardsUi.onRepaint(null);
        AisysCardsUi.resetActions();
        AisysCardsUi.clearTags();
        AisysCardsUi.select("__test_reset__");
        AisysCardsUi.select(null);
        AisysCardsUi.setQuery("");
    }

    private void render() {
        if (document == null || document.isDisposed()) return;
        try (var context = Document.withContext(document)) {
            AisysCardsUi.render(document, AisysCardsUi.query());
        }
    }

    @Test
    void shippedDetailButtonsAskAndShareOnlyTheSelectedCardWithoutAnImplicitSend() {
        KnowledgeCard card = card("selected-id", "Actual title", "Actual summary", "topic");
        CardStore.save(card);
        AisysCardsUi.select(card.id);
        render();

        assertNotNull(document.getElementById(AisysCardsUi.ASK_ID));
        assertNull(document.querySelector(".opus-card-source-state"), "the source-conversation action is absent");
        Element share = document.getElementById(AisysCardsUi.SHARE_ID);
        assertNotNull(share);
        assertEquals(List.of(AisysCardsUi.ASK_ID, AisysCardsUi.SHARE_ID),
                document.querySelector(".opus-card-actions").querySelectorAll("button").stream()
                        .map(button -> button.getAttribute("id")).toList());
        assertEquals("shareKnowledgeCard", AisysCardsUi.SHARE_ID);
        assertEquals("Share knowledge card", share.getTextContent());

        document.getElementById(AisysCardsUi.ASK_ID).click();
        assertEquals(card.id, askedId);
        assertTrue(askedDraft.contains(card.id));
        assertTrue(askedDraft.contains(card.title));
        assertTrue(askedDraft.contains(card.summary));
        assertNull(document.getElementById("send"), "the UI does not send a model message");

        share.click();
        assertEquals(card.id, sharedId);
        assertEquals(1, shareCalls);
        AisysCardsUi.select("another-selection");
        share.click();
        assertEquals(1, shareCalls, "a stale button cannot share a no-longer-selected card");
    }

    @Test
    void shareFailureUsesGenericActionFeedback() {
        KnowledgeCard card = card("share-failure", "Keep selected", "", "topic");
        CardStore.save(card);
        AisysCardsUi.select(card.id);
        render();
        shareResult = false;

        document.getElementById(AisysCardsUi.SHARE_ID).click();

        assertEquals(card.id, AisysCardsUi.selected());
        assertEquals(1, shareCalls);
        Element failure = document.getElementById(AisysCardsUi.ACTION_STATUS_ID);
        assertNotNull(failure);
        assertEquals(net.minecraft.network.chat.Component.translatable("minesystem.cards.action.failed").getString(),
                failure.getTextContent());
    }

    @Test
    void acceptedShareWaitsForCompletionAndTrueConfirmationHoldsForOneSecond() {
        KnowledgeCard card = card("share-confirmed", "Confirmed", "", "topic");
        CardStore.save(card);
        AisysCardsUi.select(card.id);
        render();
        AisysCardsUi.advanceDetailReveal(document, 10_000L);

        Element share = document.getElementById(AisysCardsUi.SHARE_ID);
        share.click();
        assertEquals("Share knowledge card", share.getTextContent(), "request acceptance is not success");
        AisysCardsUi.advanceDetailReveal(document, 11_000L);
        assertEquals("Share knowledge card", document.getElementById(AisysCardsUi.SHARE_ID).getTextContent(),
                "no acknowledgement means no success feedback");

        shareCompletion.accept(true);
        assertEquals("Share knowledge card", document.getElementById(AisysCardsUi.SHARE_ID).getTextContent(),
                "the callback queues state for the render-thread frame tick");
        AisysCardsUi.advanceDetailReveal(document, 11_001L);
        assertEquals("√ Shared", document.getElementById(AisysCardsUi.SHARE_ID).getTextContent());
        AisysCardsUi.advanceDetailReveal(document, 11_121L);
        assertEquals(1.0, Double.parseDouble(document.getElementById(AisysCardsUi.SHARE_ID)
                .getInlineStylePropertyValue("opacity")), 0.001);
        AisysCardsUi.advanceDetailReveal(document, 12_000L);
        assertEquals("√ Shared", document.getElementById(AisysCardsUi.SHARE_ID).getTextContent(),
                "success remains visible for the full one-second acknowledgement interval");
        AisysCardsUi.advanceDetailReveal(document, 12_001L);
        assertEquals("Share knowledge card", document.getElementById(AisysCardsUi.SHARE_ID).getTextContent());
        assertFalse(document.getElementById(AisysCardsUi.SHARE_ID).getClassList().contains("share-success"));
        String restoredOpacity = document.getElementById(AisysCardsUi.SHARE_ID).getInlineStylePropertyValue("opacity");
        assertTrue(restoredOpacity == null || restoredOpacity.isEmpty());
    }

    @Test
    void screenSharesTheLiveSelectedCardWithoutScanningChatHistoryForSourceConversations() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/minesystem/client/AisysCardsScreen.java"),
                StandardCharsets.UTF_8);
        assertTrue(source.contains("ClientCardSharing.share(card, completion)"));
        assertTrue(source.contains("CardStore.get(card.id) != null"), "actions revalidate against the live card store");
        assertFalse(source.contains("CardConversationSource"));
        assertFalse(source.contains("sourceConversation"));
        assertFalse(source.contains("SOURCE_LOOKUP"));
        assertFalse(source.contains("getChatStore"));
        assertFalse(source.contains("ThreadPoolExecutor"));
        assertFalse(source.contains("ArrayBlockingQueue"));
    }


    @Test
    void orderedStepsLegacyDefaultsAndMixedSectionsRenderAsCoherentContent() throws Exception {
        KnowledgeCard card = card("kinds", "Kinds", "", "topic");
        card.sections.add(KnowledgeCard.Section.steps("Order", List.of("first", "second")));
        card.sections.add(KnowledgeCard.Section.of("List", List.of("alpha", "beta")));
        card.sections.add(KnowledgeCard.Section.prose("Mixed", "explanation"));
        card.sections.get(2).items.add("follow-up");
        CardStore.save(card);

        Files.writeString(temp.resolve("cards/legacy.json"),
                "{\"id\":\"legacy\",\"title\":\"Legacy\",\"sections\":["
                        + "{\"heading\":\"old\",\"items\":[\"old item\"]},"
                        + "{\"heading\":\"unknown\",\"kind\":\"custom\",\"items\":[\"unknown item\"]}]}",
                StandardCharsets.UTF_8);
        KnowledgeCard legacy = CardStore.get("legacy");
        assertEquals(KnowledgeCard.Section.KIND_LIST, legacy.sections.get(0).kind);
        assertEquals(KnowledgeCard.Section.KIND_LIST, legacy.sections.get(1).kind);

        AisysCardsUi.select(card.id);
        render();
        Element detail = document.getElementById(AisysCardsUi.DETAIL_ID);
        Element ordered = detail.querySelector("ol.opus-card-steps");
        assertNotNull(ordered);
        assertEquals(List.of("first", "second"), ordered.getChildren().stream().map(Element::getTextContent).toList());
        assertNotNull(detail.querySelector("ul.opus-card-list"));
        assertTrue(detail.getTextContent().contains("explanation"));
        assertTrue(detail.getTextContent().contains("follow-up"));

        AisysCardsUi.select("legacy");
        render();
        assertNotNull(document.getElementById(AisysCardsUi.DETAIL_ID).querySelector("ul.opus-card-list"));
    }

    @Test
    void deletionNeedsTwoClicksExpiresAndIsBoundToTheSameSelectedIdentity() {
        KnowledgeCard first = card("delete-one", "one", "", "topic");
        KnowledgeCard second = card("delete-two", "two", "", "topic");
        CardStore.save(first);
        CardStore.save(second);
        AisysCardsUi.select(first.id);
        render();

        document.getElementById(AisysCardsUi.DELETE_ID).click();
        assertNotNull(CardStore.get(first.id), "the first click only arms confirmation");
        AisysCardsUi.select(second.id);
        render();
        document.getElementById(AisysCardsUi.DELETE_ID).click();
        assertNotNull(CardStore.get(second.id), "a selection change cannot reuse the old confirmation");
        assertEquals(0, deleteCalls);

        AisysCardsUi.select(first.id);
        render();
        document.getElementById(AisysCardsUi.DELETE_ID).click();
        AisysCardsUi.tickDeleteConfirmation(System.currentTimeMillis() + 4_000L);
        document.getElementById(AisysCardsUi.DELETE_ID).click();
        assertNotNull(CardStore.get(first.id), "an expired confirmation returns to the first-click state");

        document.getElementById(AisysCardsUi.DELETE_ID).click();
        assertNull(CardStore.get(first.id), "only the second deliberate click deletes");
        assertEquals(1, deleteCalls);
    }

    @Test
    void persistenceFailureIsVisibleAndLeavesTheCardSelected() {
        KnowledgeCard card = card("undeletable", "still here", "", "topic");
        CardStore.save(card);
        AisysCardsUi.select(card.id);
        render();
        deleteResult = false;

        document.getElementById(AisysCardsUi.DELETE_ID).click();
        document.getElementById(AisysCardsUi.DELETE_ID).click();

        assertEquals(card.id, AisysCardsUi.selected());
        assertNotNull(CardStore.get(card.id));
        assertEquals(1, deleteCalls);
        Element failure = document.getElementById(AisysCardsUi.ACTION_STATUS_ID);
        assertNotNull(failure);
        assertEquals(net.minecraft.network.chat.Component.translatable("minesystem.cards.delete.failed").getString(),
                failure.getTextContent());
    }

    @Test
    void textSearchAndTagsRemainAnAndFilter() {
        KnowledgeCard red = card("red-card", "red quarry", "stone", "red");
        KnowledgeCard blue = card("blue-card", "blue quarry", "stone", "blue");
        CardStore.save(red);
        CardStore.save(blue);
        AisysCardsUi.setTagSelected("red", true);
        render();
        assertEquals(1, document.getElementById(AisysCardsUi.CARDS_ID).getChildren().size());

        AisysCardsUi.setQuery("blue");
        render();
        assertTrue(document.getElementById(AisysCardsUi.CARDS_ID).querySelectorAll(".card-row").isEmpty());
        assertNull(AisysCardsUi.selected());
        Element empty = document.getElementById(AisysCardsUi.CARDS_ID).querySelector(".empty-state");
        assertNotNull(empty);
        assertEquals(net.minecraft.network.chat.Component.translatable("minesystem.cards.noMatch").getString(),
                empty.getTextContent());
        assertNotNull(document.getElementById("emptyClearAll"), "empty result offers a working clear-all control");
        AisysCardsUi.setQuery("red");
        render();
        assertEquals(1, document.getElementById(AisysCardsUi.CARDS_ID).getChildren().size());
        assertEquals("red-card", AisysCardsUi.selected());
    }

    private static KnowledgeCard card(String id, String title, String summary, String tag) {
        KnowledgeCard card = new KnowledgeCard();
        card.id = id;
        card.title = title;
        card.summary = summary;
        card.tags = new java.util.ArrayList<>(List.of(tag));
        return card;
    }
}
