package com.shiyuan.chat.eval;

import java.math.BigDecimal;
import java.util.List;
import java.util.regex.Pattern;

import com.shiyuan.chat.ChatUsage;

/**
 * Grades one agent-eval answer. Checks that apply (spec, Scoring): tools always; facts for {@code answer} with
 * facts, the not-covered phrase for {@code not_covered}; language always. A decline is graded by its tools (none
 * may run) and its language.
 */
public final class AgentScorer {

    /** The answer said the club rules don't cover it (English or Chinese). */
    static final Pattern NOT_COVERED = Pattern.compile(
            "(don't|do not|doesn't|does not)\\s+(cover|mention|say|address)|not covered|no (stated |specific )?rule"
                    + "|没有(相关)?(的)?规定|没有提到|不涵盖|未涉及|没有涉及",
            Pattern.CASE_INSENSITIVE);

    /**
     * @param toolsOk every mustCall ran and no forbidden tool ran
     * @param missing mustCall tools that didn't run
     * @param violations forbidden tools that ran (each once)
     * @param factsOk null when no fact check applies
     */
    public record Scored(AgentCase c, String answer, List<String> tools, boolean toolsOk, List<String> missing,
                         List<String> violations, Boolean factsOk, boolean languageOk, long in, long out,
                         BigDecimal cost, long millis) {

        public boolean passed() {
            return toolsOk && (factsOk == null || factsOk) && languageOk;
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
            case "answer" -> c.facts().isEmpty() ? null : c.facts().stream()
                    .allMatch(f -> Pattern.compile(f, Pattern.CASE_INSENSITIVE).matcher(text).find());
            default -> null;
        };
        return new Scored(c, text, List.copyOf(tools), missing.isEmpty() && violations.isEmpty(), missing, violations,
                factsOk, inLanguage(text, c.lang()), usage.inputTokens(), usage.outputTokens(), usage.cost(), millis);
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
