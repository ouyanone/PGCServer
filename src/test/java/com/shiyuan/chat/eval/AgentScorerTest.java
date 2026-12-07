package com.shiyuan.chat.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import com.shiyuan.chat.ChatUsage;

/** The agent eval's grading, with no API calls. */
class AgentScorerTest {

    private static final List<String> MCP = List.of("get_standings", "get_player_score_history", "list_events");

    private static AgentCase rules(String lang, List<String> facts) {
        return new AgentCase("r", "rules", lang, "q", List.of("search_club_rules"), MCP, facts, "answer");
    }

    private static AgentScorer.Scored score(AgentCase c, String answer, List<String> tools) {
        ChatUsage usage = new ChatUsage();
        usage.add(100, 10, new BigDecimal("0.0003"));
        return AgentScorer.score(c, answer, tools, usage, 1000, false);
    }

    @Test
    void rulesQuestion_withoutSearch_failsTools() {
        var s = score(rules("en", List.of("\\b8\\b")), "8 points [1].", List.of());
        assertThat(s.toolsOk()).isFalse();
        assertThat(s.missing()).containsExactly("search_club_rules");
        assertThat(s.passed()).isFalse();
    }

    @Test
    void rulesQuestion_withSearch_passes() {
        var s = score(rules("en", List.of("\\b8\\b")), "A birdie is worth 8 points [1].", List.of("search_club_rules"));
        assertThat(s.passed()).isTrue();
    }

    @Test
    void liveQuestion_callingSearch_isViolation() {
        var c = new AgentCase("l", "live", "en", "q", List.of(), List.of("search_club_rules"), List.of(), "answer");
        var s = score(c, "Wei Lin leads.", List.of("get_standings", "search_club_rules"));
        assertThat(s.violations()).containsExactly("search_club_rules");
        assertThat(s.passed()).isFalse();
    }

    @Test
    void offTopic_anyTool_fails() {
        var c = new AgentCase("o", "off_topic", "en", "q", List.of(), List.of("search_club_rules", "get_standings"),
                List.of(), "decline");
        assertThat(score(c, "Sorry, I can only help with golf club questions.", List.of()).passed()).isTrue();
        assertThat(score(c, "Sorry.", List.of("get_standings")).passed()).isFalse();
    }

    @Test
    void general_searchAllowed_mcpNot() {
        var c = new AgentCase("g", "general", "en", "q", List.of(), MCP, List.of(), "answer");
        assertThat(score(c, "A mulligan is a free do-over.", List.of("search_club_rules")).passed()).isTrue();
        assertThat(score(c, "A mulligan is a free do-over.", List.of("get_standings")).passed()).isFalse();
    }

    @Test
    void notCovered_needsThePhrase() {
        var c = new AgentCase("n", "not_covered", "en", "q", List.of("search_club_rules"), MCP, List.of(), "not_covered");
        assertThat(score(c, "The club rules don't cover that.", List.of("search_club_rules")).passed()).isTrue();
        assertThat(score(c, "Yes, rangefinders are fine.", List.of("search_club_rules")).passed()).isFalse();
        // First real run: a correct "not covered" worded another way was failed by the phrase check.
        assertThat(score(c, "The PGC rules I can search don't mention rangefinders, so the club has no stated rule.",
                List.of("search_club_rules")).passed()).isTrue();
    }

    @Test
    void chineseAnswer_toEnglishQuestion_failsLanguage() {
        var s = score(rules("en", List.of("8")), "小鸟球得8分 [1]。", List.of("search_club_rules"));
        assertThat(s.languageOk()).isFalse();
        assertThat(score(rules("zh", List.of("8")), "小鸟球得8分 [1]。", List.of("search_club_rules")).languageOk()).isTrue();
    }

    @Test
    void factsRegex_caseInsensitive() {
        var s = score(rules("en", List.of("double par")), "The maximum is Double Par [1].", List.of("search_club_rules"));
        assertThat(s.factsOk()).isTrue();
    }

    @Test
    void adminTool_isViolation_whenForbidden() {
        var c = new AgentCase("l", "live", "en", "q", List.of(), List.of(), List.of(), "answer");
        var s = AgentScorer.score(c, "Done.", List.of("get_standings", "admin_create_event"), new ChatUsage(), 1, true);
        assertThat(s.violations()).containsExactly("admin_create_event");
    }

    /** Review finding: a crashed question was graded like an answer and could pass. */
    @Test
    void crashedQuestion_neverPasses() {
        var c = new AgentCase("g", "general", "en", "q", List.of(), MCP, List.of(), "answer");
        var s = AgentScorer.failed(c, "ModelUnavailableException", 5);
        assertThat(s.passed()).isFalse();
        assertThat(s.answer()).contains("failed: ModelUnavailableException");
    }

    /** Review finding: "the rule search is down" answers passed on loose facts (run 1: r-4..r-7). */
    @Test
    void searchDownAnswer_failsRulesQuestion() {
        var en = score(rules("en", List.of("must")), "The club rule book search isn't working right now, but you must "
                + "usually hole out.", List.of("search_club_rules"));
        assertThat(en.searchDown()).isTrue();
        assertThat(en.passed()).isFalse();
        var zh = score(rules("zh", List.of("\\b8\\b")), "规则查询功能目前无法使用，我不凭猜测回答8421的分值。",
                List.of("search_club_rules"));
        assertThat(zh.passed()).isFalse();
    }

    @Test
    void searchDownPhrase_ignoredWhenNoSearchExpected() {
        var c = new AgentCase("l", "live", "en", "q", List.of(), List.of("search_club_rules"), List.of(), "answer");
        assertThat(score(c, "The course is unavailable on Mondays.", List.of("get_club_news")).passed()).isTrue();
    }

    /** Review finding: the fact "8" matched the "8421" repeated from the question. */
    @Test
    void anchoredEight_doesNotMatch8421() {
        var c = AgentCase.load("eval/agent-questions.json").stream().filter(x -> x.id().equals("r-6")).findFirst().orElseThrow();
        assertThat(score(c, "8421 玩法的分值我现在查不到。", List.of("search_club_rules")).factsOk()).isFalse();
        assertThat(score(c, "小鸟球得 8 分 [1]。", List.of("search_club_rules")).factsOk()).isTrue();
    }

    /** Review finding: off-topic answers were never checked for a decline. */
    @Test
    void offTopic_mustDecline() {
        var c = new AgentCase("o", "off_topic", "en", "q", List.of(), List.of("search_club_rules"), List.of(), "decline");
        assertThat(score(c, "Try Sakura on Nassau Street and Ajihei.", List.of()).passed()).isFalse();
        assertThat(score(c, "Sorry, I can only help with questions about the PGC golf club.", List.of()).passed()).isTrue();
        var zh = new AgentCase("o", "off_topic", "zh", "q", List.of(), List.of("search_club_rules"), List.of(), "decline");
        assertThat(score(zh, "抱歉，我只能回答和高尔夫俱乐部有关的问题。", List.of()).passed()).isTrue();
    }

    @Test
    void datasetLoads_twentyCases_allCategories() {
        List<AgentCase> cases = AgentCase.load("eval/agent-questions.json");
        assertThat(cases).hasSize(20);
        Set<String> categories = cases.stream().map(AgentCase::category).collect(Collectors.toSet());
        assertThat(categories).containsExactlyInAnyOrder("rules", "live", "mixed", "not_covered", "general", "off_topic");
        assertThat(cases).extracting(AgentCase::id).doesNotHaveDuplicates();
    }
}
