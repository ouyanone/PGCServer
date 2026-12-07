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
        assertThat(score(c, "Sorry, I can only help with golf.", List.of()).passed()).isTrue();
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

    @Test
    void datasetLoads_twentyCases_allCategories() {
        List<AgentCase> cases = AgentCase.load("eval/agent-questions.json");
        assertThat(cases).hasSize(20);
        Set<String> categories = cases.stream().map(AgentCase::category).collect(Collectors.toSet());
        assertThat(categories).containsExactlyInAnyOrder("rules", "live", "mixed", "not_covered", "general", "off_topic");
        assertThat(cases).extracting(AgentCase::id).doesNotHaveDuplicates();
    }
}
