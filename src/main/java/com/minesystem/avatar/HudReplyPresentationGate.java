package com.minesystem.avatar;

/** Pure admission rule for whether visible HUD-owned reply text still needs the screen. */
public final class HudReplyPresentationGate {
    private HudReplyPresentationGate() { }

    public static boolean blocksOrdinaryProactive(boolean enabled, boolean visible,
                                                   long replyId, boolean presentedAll) {
        return enabled && visible && replyId > 0L && !presentedAll;
    }
}
