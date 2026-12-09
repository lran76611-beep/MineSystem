package com.minesystem.agent;

/**
 * Rules about reading tool receipts that every conversation needs, whatever the persona.
 *
 * <p>They live in code because the places a rule could otherwise go are all editable by the player:
 * {@code PromptSettings.toolGuidance} can be rewritten or cleared, and personas are written by players
 * who cannot be expected to know them. Receipts also carry a short form of the card rule themselves
 * (the {@code minesystem.receipt.card.*} lines), so it holds even when the prompt is trimmed.
 */
public final class ToolReceiptRules {
    /** A shown or created card is already on the player's screen in full. */
    public static final String CARD_REPLY =
            "工具回执说已展示或已创建卡片时（「已展示卡片」「已创建卡片」或 Card shown / Card created），"
                    + "用户已经看到完整卡片：speak 只说结论或下一步，不要复述卡片里的内容。"
                    + "要谈一张卡，先展示或创建它，再开口。";

    private ToolReceiptRules() { }
}
