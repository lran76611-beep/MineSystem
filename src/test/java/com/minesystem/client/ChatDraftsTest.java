package com.minesystem.client;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ChatDraftsTest {
    @Test void draftsFollowConversationIdentityAndPreserveWhitespace() {
        Object first = new Object();
        Object second = new Object();
        ChatDrafts.remember(first, "  unfinished\ntext  ");
        assertEquals("  unfinished\ntext  ", ChatDrafts.recall(first));
        assertEquals("", ChatDrafts.recall(second));
        ChatDrafts.remember(second, "different world");
        ChatDrafts.remember(first, "");
        assertEquals("", ChatDrafts.recall(first));
        assertEquals("different world", ChatDrafts.recall(second));
    }

    @Test void explicitQuestionAppendsWithoutReplacingOrSendingTheDraft() {
        assertEquals("ask about card", ChatDrafts.appendQuestion("", "ask about card"));
        assertEquals("  existing draft  \n  ask about task",
                ChatDrafts.appendQuestion("  existing draft  \n", "ask about task"));
        assertEquals("draft", ChatDrafts.appendQuestion("draft", "  "));
        assertEquals("question", ChatDrafts.appendQuestion(null, "question"));
        assertEquals("", ChatDrafts.recall(null));
        ChatDrafts.remember(null, "must not become a global draft");
        assertEquals("", ChatDrafts.recall(null));
    }
}
