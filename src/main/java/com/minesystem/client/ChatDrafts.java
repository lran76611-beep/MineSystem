package com.minesystem.client;

import java.util.Map;
import java.util.WeakHashMap;

/** Session-only drafts follow the actual conversation object, never the selected screen. */
public final class ChatDrafts {
    private static final Map<Object, String> DRAFTS = new WeakHashMap<>();

    private ChatDrafts() { }

    public static synchronized String recall(Object conversation) {
        return conversation == null ? "" : DRAFTS.getOrDefault(conversation, "");
    }

    public static synchronized void remember(Object conversation, String text) {
        if (conversation == null) return;
        if (text == null || text.isEmpty()) DRAFTS.remove(conversation);
        else DRAFTS.put(conversation, text);
    }

    /** An explicit cross-page question preserves every character of an existing draft. */
    public static String appendQuestion(String draft, String question) {
        String existing = draft == null ? "" : draft;
        if (question == null || question.isBlank()) return existing;
        return existing.isEmpty() ? question : existing + "  " + question;
    }
}
