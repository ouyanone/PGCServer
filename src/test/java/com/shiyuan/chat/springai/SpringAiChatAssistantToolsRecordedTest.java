package com.shiyuan.chat.springai;

import static com.shiyuan.chat.springai.FakeAnthropicServer.text;
import static com.shiyuan.chat.springai.FakeAnthropicServer.toolUse;
import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.shiyuan.chat.ChatAssistant;
import com.shiyuan.chat.ChatPricing;
import com.shiyuan.chat.ChatRole;
import com.shiyuan.chat.ChatUsage;
import com.shiyuan.chat.FakeMcpServer;
import com.shiyuan.chat.QuestionLimits;

/** The assistant records, in ChatUsage, the names of the tools that actually ran (agent eval, live check). */
class SpringAiChatAssistantToolsRecordedTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 7);
    private static final ChatPricing PRICING = new ChatPricing(Map.of("claude-sonnet-5-5",
            new ChatPricing.Price(new BigDecimal("2.00"), new BigDecimal("10.00"))));

    @TempDir
    Path dir;

    private final FakeAnthropicServer claude;
    private final FakeMcpServer mcp;
    private final ChatUsage usage = new ChatUsage();

    SpringAiChatAssistantToolsRecordedTest() throws Exception {
        claude = new FakeAnthropicServer();
        mcp = new FakeMcpServer();
    }

    @AfterEach
    void stop() {
        claude.close();
        mcp.close();
    }

    private String ask(int maxToolCalls) {
        QuestionLimits limits = new QuestionLimits(maxToolCalls, Duration.ofSeconds(35));
        var rules = ClubRulesSearch.load(ClubRulesSearchTest.storeFile(dir), new ClubRulesSearchTest.FakeEmbeddings()).tool();
        var assistant = new SpringAiChatAssistant(new SpringAiModels("test-key", claude.url(), "claude-sonnet-5-5", 2048),
                PRICING, "claude-sonnet-5-5", limits, limits, mcp.url(), Clock.systemUTC(), rules);
        return assistant.answer("q", Optional.empty(), List.of(), "tok", usage, TODAY, ChatRole.MEMBER);
    }

    @Test
    void mcpAndRulesTools_recordedInOrder() {
        claude.reply(toolUse("toolu_1", "get_standings", "{}", "", 100, 10),
                toolUse("toolu_2", "search_club_rules", "{\"query\":\"8421\"}", "", 100, 10),
                text("Done.", "end_turn", 100, 10));
        assertThat(ask(5)).isEqualTo("Done.");
        assertThat(usage.toolNames()).containsExactly("get_standings", "search_club_rules");
    }

    @Test
    void repeatedCall_keptTwice() {
        claude.reply(toolUse("toolu_1", "get_standings", "{}", "", 100, 10),
                toolUse("toolu_2", "get_standings", "{}", "", 100, 10),
                text("Done.", "end_turn", 100, 10));
        ask(5);
        assertThat(usage.toolNames()).containsExactly("get_standings", "get_standings");
    }

    @Test
    void notOfferedTool_notRecorded() {
        claude.reply(toolUse("toolu_1", "admin_create_tournament", "{}", "", 100, 10),
                text("I can't do that.", "end_turn", 100, 10));
        ask(5);
        assertThat(usage.toolNames()).isEmpty();
    }

    @Test
    void limitStoppedRound_notRecorded() {
        // Two tool calls in one round with a limit of one: the round is stopped before anything runs.
        String two = toolUse("toolu_1", "get_standings", "{}",
                "{\"type\":\"tool_use\",\"id\":\"toolu_2\",\"name\":\"search_club_rules\",\"input\":{\"query\":\"x\"}},",
                100, 10);
        claude.reply(two);
        assertThat(ask(1)).isEqualTo(ChatAssistant.TOO_MANY_LOOKUPS);
        assertThat(usage.toolNames()).isEmpty();
    }
}
