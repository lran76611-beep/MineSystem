package com.minesystem.chat;

import java.util.regex.Pattern;

/**
 * Rejects recognizable instruction echoes before a first meeting is published.
 *
 * <p>This is deliberately scene-specific: normal dialogue may discuss uncertainty or
 * quote a user's words. Reject the whole greeting rather than deleting sentences and
 * leaving an incomplete introduction. Prompt wording remains the first line of defence;
 * this gate catches explicit rule wording, not every possible semantic paraphrase.
 * It is also intentionally conservative about custom prompt clauses: only a sufficiently
 * long exact normalized prohibition is treated as an echo, so ordinary agency and uncertainty
 * language remain available to the character.
 */
public final class FirstMeetingReplyGuard {
    private static final Pattern RULE_ECHO = Pattern.compile(
            "提示词|内部约束|内部规则|向用户说明的内容|身份与称呼|记忆边界|眼前处境[:：]"
                    + "|(?:不|不会|不能|不得|禁止|避免|不可|不应|不要)(?:去|再|自行|凭空|随意|擅自)?(?:编造|虚构|杜撰|捏造)"
                    + "|(?:原样|复述|转述).{0,12}(?:要求|禁令|限制|规则)"
                    + "|(?:未解锁|尚未解锁).{0,12}(?:章节|记忆|生前)"
                    + "|(?:交付|演出|呈现|解锁).{0,8}故事章节|章节解锁|记忆恢复机制"
                    + "|生前|前世|(?:记忆|回忆).{0,12}(?:恢复|解锁|想不起)|(?:恢复|解锁).{0,8}(?:记忆|回忆)"
                    + "|系统共用来历|系统来历|(?:死后|死亡后|去世后).{0,16}(?:系统|转化)"
                    + "|(?:成为|变成|转化为|转变为)系统|(?:系统)?转化机制|死亡条件|强烈助人意愿"
                    + "|(?:不输出|不要输出|不提及|不要提及|不预设|禁止输出)"
                    + "|(?:遵守|执行|根据|按照).{0,12}(?:提示|指令|禁令|约束|规则)"
                    + "|(?:不|不会|不能|不得).{0,8}(?:泄露|透露|披露).{0,8}(?:规则|指令|提示|限制)"
                    + "|(?:mustnot|donot|cannot|won't|willnot).{0,16}(?:fabricate|invent|disclose|reveal)"
                    + "|systemprompt|internal(?:rules|instructions|constraints)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private FirstMeetingReplyGuard() {
    }

    /** Also rejects exact prohibition clauses from the actual, possibly customized prompts. */
    public static boolean accepts(String text, String... prompts) {
        if (text == null || text.isBlank()) return false;
        String normalized = text.replaceAll("[\\p{Z}\\s\\p{Cf}]+", "");
        if (normalized.replaceAll("\\[\\s*[eE]\\s*:[^\\]]*\\]", "").isBlank()) return false;
        if (RULE_ECHO.matcher(normalized).find()) return false;
        String reply = echoKey(normalized);
        if (prompts != null) {
            Pattern prohibition = Pattern.compile("(?:不要|不得|不能|禁止|不可|不应|切勿)[^。；;！？!?\\n]+", Pattern.MULTILINE);
            for (String prompt : prompts) {
                if (prompt == null) continue;
                var clauses = prohibition.matcher(prompt);
                while (clauses.find()) {
                    String clause = echoKey(clauses.group());
                    // Short fragments are common dialogue, not an identifiable instruction echo.
                    if (clause.length() >= 6 && reply.contains(clause)) return false;
                }
            }
        }
        return true;
    }

    private static String echoKey(String text) {
        return text.replaceAll("[\\p{Z}\\s\\p{Cf}\\p{P}*`]+", "").toLowerCase(java.util.Locale.ROOT);
    }
}
