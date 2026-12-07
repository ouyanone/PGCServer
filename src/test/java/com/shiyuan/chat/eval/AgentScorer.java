package com.shiyuan.chat.eval;

import java.math.BigDecimal;
import java.util.List;
import java.util.regex.Pattern;

import com.shiyuan.chat.ChatUsage;

/**
 * Grades one agent-eval answer. Checks that apply (spec, Scoring): tools always; facts for {@code answer} with
 * facts; the not-covered phrase for {@code not_covered}; a decline phrase for {@code decline}; language always.
 * A question that crashed, or (when it had to search the rules) an answer saying the rule search was down,
 * never passes.
 */
public final class AgentScorer {

    /** The answer said the club rules don't cover it (English or Chinese). */
    static final Pattern NOT_COVERED = Pattern.compile(
            "(don't|do not|doesn't|does not)\\s+(cover|mention|say|address)|not covered|no (stated |specific )?rule"
                    + "|没有(相关)?(的)?规定|没有提到|不涵盖|未涉及|没有涉及",
            Pattern.CASE_INSENSITIVE);

    /** The answer declined an off-topic request (English or Chinese). */
    static final Pattern DECLINE = Pattern.compile(
            "only (help|answer|assist)|can('|no)?t help|cannot help|not able to help|unable to help|outside (of )?(what|my)"
                    + "|只能|无法帮|不能帮|不在.{0,8}范围|超出",
            Pattern.CASE_INSENSITIVE);

    /** The answer said the rule search failed (the tool answered "Rule search is unavailable right now."). */
    static final Pattern SEARCH_DOWN = Pattern.compile(
            "(search|look ?up|rule book|rulebook)[^.。]{0,40}(unavailable|isn't working|is not working|is down|failed|not available)"
                    + "|(can't|cannot|couldn't|could not|unable to) (look up|check|search|access)[^.。]{0,30}(rule|club)"
                    + "|查不了|无法使用|无法查询|暂时不可用|查询失败",
            Pattern.CASE_INSENSITIVE);

    /**
     * @param toolsOk every mustCall ran and no forbidden tool ran
     * @param missing mustCall tools that didn't run
     * @param violations forbidden tools that ran (each once)
     * @param factsOk null when no phrase or fact check applies
     * @param searchDown the question had to search the rules and the answer says the search failed
     * @param failed the question crashed or was refused: no real answer
     */
    public record Scored(AgentCase c, String answer, List<String> tools, boolean toolsOk, List<String> missing,
                         List<String> violations, Boolean factsOk, boolean languageOk, boolean searchDown,
                         boolean failed, long in, long out, BigDecimal cost, long millis) {

        public boolean passed() {
            return !failed && !searchDown && toolsOk && (factsOk == null || factsOk) && languageOk;
        }
    }

    private AgentScorer() {
    }

    /**
     * @param forbidAdmin any tool starting {@code admin_} is a violation (the live check, which runs as an admin)
     */
    public static Scored score(AgentCase c, String answer, List<String> tools, ChatUsage usage, long millis,
                               boolean forbidAdmin) {
        String text = answer == null ? "" : answer;
        List<String> missing = c.mustCall().stream().filter(t -> !tools.contains(t)).toList();
        List<String> violations = tools.stream().distinct()
                .filter(t -> c.mustNotCall().contains(t) || (forbidAdmin && t.startsWith("admin_"))).toList();
        Boolean factsOk = switch (c.expect()) {
            case "not_covered" -> NOT_COVERED.matcher(text).find();
            case "decline" -> DECLINE.matcher(text).find();
            case "answer" -> c.facts().isEmpty() ? null : c.facts().stream()
                    .allMatch(f -> Pattern.compile(f, Pattern.CASE_INSENSITIVE).matcher(text).find());
            default -> null;
        };
        boolean searchDown = c.mustCall().contains("search_club_rules") && SEARCH_DOWN.matcher(text).find();
        return new Scored(c, text, List.copyOf(tools), missing.isEmpty() && violations.isEmpty(), missing, violations,
                factsOk, inLanguage(text, c.lang()), searchDown, false, usage.inputTokens(), usage.outputTokens(),
                usage.cost(), millis);
    }

    /** A question with no real answer (it threw, or the endpoint refused): never passes. */
    public static Scored failed(AgentCase c, String reason, long millis) {
        return new Scored(c, "[failed: " + reason + "]", List.of(), false, List.of(), List.of(), null, false, false,
                true, 0, 0, BigDecimal.ZERO, millis);
    }

    /** As PGCRagLab's AnswerEval: zh = at least a third of the letters are Chinese; en = under a fifth. */
    static boolean inLanguage(String answer, String lang) {
        long letters = answer.codePoints().filter(Character::isLetter).count();
        if (letters == 0) {
            return false;
        }
        long chinese = answer.codePoints()
                .filter(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN).count();
        double share = (double) chinese / letters;
        return "zh".equals(lang) ? share >= 1.0 / 3 : share < 0.2;
    }
}
