package com.shiyuan.chat.springai;

import static com.shiyuan.chat.springai.FakeAnthropicServer.text;
import static com.shiyuan.chat.springai.FakeAnthropicServer.toolUse;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.StreamSupport;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.tool.ToolCallback;

import com.fasterxml.jackson.databind.JsonNode;
import com.shiyuan.chat.ChatPricing;
import com.shiyuan.chat.ChatPrompt;
import com.shiyuan.chat.ChatRole;
import com.shiyuan.chat.ChatUsage;
import com.shiyuan.chat.FakeMcpServer;
import com.shiyuan.chat.ModelUnavailableException;
import com.shiyuan.chat.QuestionLimits;

/** RAG Stage 6: the search_club_rules tool offered beside the MCP tools. */
class SpringAiChatAssistantRulesTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 7);
    private static final QuestionLimits LIMITS = new QuestionLimits(5, Duration.ofSeconds(35));
    private static final ChatPricing PRICING = new ChatPricing(Map.of("claude-sonnet-5-5",
            new ChatPricing.Price(new BigDecimal("2.00"), new BigDecimal("10.00"))));

    @TempDir
    Path dir;

    private final FakeAnthropicServer claude;
    private final FakeMcpServer mcp;
    private final ClubRulesSearchTest.FakeEmbeddings embeddings = new ClubRulesSearchTest.FakeEmbeddings();

    SpringAiChatAssistantRulesTest() throws Exception {
        claude = new FakeAnthropicServer();
        mcp = new FakeMcpServer();
    }

    @AfterEach
    void stop() {
        claude.close();
        mcp.close();
    }

    private ToolCallback rulesTool() {
        return ClubRulesSearch.load(ClubRulesSearchTest.storeFile(dir), embeddings).tool();
    }

    private SpringAiChatAssistant assistant(ToolCallback rulesTool, Clock clock) {
        return new SpringAiChatAssistant(new SpringAiModels("test-key", claude.url(), "claude-sonnet-5-5", 2048),
                PRICING, "claude-sonnet-5-5", LIMITS, LIMITS, mcp.url(), clock, rulesTool);
    }

    private String ask(SpringAiChatAssistant a, ChatRole role) {
        return a.answer("How many points is a birdie in 8421?", Optional.empty(), List.of(), "tok", new ChatUsage(),
                TODAY, role);
    }

    private String ask(ToolCallback rulesTool) {
        return ask(assistant(rulesTool, Clock.systemUTC()), ChatRole.MEMBER);
    }

    private static List<String> toolNames(JsonNode request) {
        return StreamSupport.stream(request.path("tools").spliterator(), false).map(t -> t.path("name").asText()).toList();
    }

    private static String system(JsonNode request) {
        JsonNode s = request.path("system");
        if (s.isTextual()) {
            return s.asText();
        }
        StringBuilder text = new StringBuilder();
        s.forEach(block -> text.append(block.path("text").asText()));
        return text.toString();
    }

    private JsonNode lastMessage(int request) {
        JsonNode msgs = claude.requests.get(request).path("messages");
        return msgs.get(msgs.size() - 1);
    }

    @Test
    void rulesTool_offeredAfterMcpTools_andPromptLine() {
        claude.reply(text("Hi.", "end_turn", 10, 2));
        ask(rulesTool());
        List<String> names = toolNames(claude.requests.get(0));
        assertThat(names).contains("get_standings");
        assertThat(names.get(names.size() - 1)).isEqualTo("search_club_rules");
        assertThat(system(claude.requests.get(0))).contains("call search_club_rules");
        // Club rules differ from the standard ones (a lost ball, for one), so a rules question always checks.
        assertThat(system(claude.requests.get(0))).contains("search_club_rules first").contains("even if")
                .doesNotContain("general golf questions (rules");
    }

    @Test
    void rulesToolRound_thenAnswer_noMcpCall() {
        claude.reply(toolUse("toolu_1", "search_club_rules", "{\"query\":\"8421 birdie\"}", "", 100, 10),
                text("8 points [1].", "end_turn", 200, 10));
        assertThat(ask(rulesTool())).isEqualTo("8 points [1].");
        assertThat(mcp.count("tools/call")).isZero();
        JsonNode result = lastMessage(1).path("content").get(0);
        assertThat(result.path("type").asText()).isEqualTo("tool_result");
        assertThat(result.toString()).contains("[1] Rules > 8421");
    }

    @Test
    void rulesToolFailure_claudeStillAnswers() {
        embeddings.fail = true;
        claude.reply(toolUse("toolu_1", "search_club_rules", "{\"query\":\"8421\"}", "", 100, 10),
                text("I couldn't check the rules.", "end_turn", 200, 10));
        assertThat(ask(rulesTool())).isEqualTo("I couldn't check the rules.");
        assertThat(lastMessage(1).toString()).contains(ClubRulesSearch.UNAVAILABLE);
    }

    @Test
    void adminGetsRulesToolToo() {
        claude.reply(text("Hi.", "end_turn", 10, 2));
        ask(assistant(rulesTool(), Clock.systemUTC()), ChatRole.ADMIN);
        assertThat(toolNames(claude.requests.get(0))).contains("search_club_rules");
    }

    @Test
    void unconfigured_noRulesToolNoPromptLine() {
        claude.reply(text("Hi.", "end_turn", 10, 2));
        ask((ToolCallback) null);
        assertThat(toolNames(claude.requests.get(0))).doesNotContain("search_club_rules");
        String system = system(claude.requests.get(0));
        assertThat(system).doesNotContain("search_club_rules")
                .isEqualTo(ChatPrompt.system(Optional.empty(), TODAY, ChatRole.MEMBER));
        assertThat(ChatPrompt.system(Optional.empty(), TODAY, ChatRole.MEMBER, false))
                .isEqualTo(ChatPrompt.system(Optional.empty(), TODAY, ChatRole.MEMBER));
    }

    @Test
    void deadlinePassed_beforeRulesSearch_modelUnavailable() {
        // Clock reads: deadline set, loop check, check before running tools, then the tool's own check (late).
        Instant t0 = Instant.parse("2026-12-07T12:00:00Z");
        Deque<Instant> times = new ArrayDeque<>(List.of(t0, t0, t0, t0.plusSeconds(40)));
        Clock clock = new Clock() {
            @Override public ZoneId getZone() { return ZoneId.of("UTC"); }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() { return times.size() > 1 ? times.poll() : times.peek(); }
        };
        claude.reply(toolUse("toolu_1", "search_club_rules", "{\"query\":\"8421\"}", "", 100, 10),
                text("late", "end_turn", 1, 1));
        assertThatThrownBy(() -> ask(assistant(rulesTool(), clock), ChatRole.MEMBER))
                .isInstanceOf(ModelUnavailableException.class);
        assertThat(embeddings.queries).isEmpty();
        assertThat(claude.requests).hasSize(1);
    }
}
