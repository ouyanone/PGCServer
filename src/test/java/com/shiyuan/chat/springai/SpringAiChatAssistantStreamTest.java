package com.shiyuan.chat.springai;

import static com.shiyuan.chat.springai.FakeAnthropicServer.text;
import static com.shiyuan.chat.springai.FakeAnthropicServer.toolUse;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.shiyuan.chat.ChatAssistant;
import com.shiyuan.chat.ChatPricing;
import com.shiyuan.chat.ChatRole;
import com.shiyuan.chat.ChatUsage;
import com.shiyuan.chat.FakeMcpServer;
import com.shiyuan.chat.ModelUnavailableException;
import com.shiyuan.chat.QuestionLimits;

/** The same assistant and the same rules, with Claude's reply streamed. */
class SpringAiChatAssistantStreamTest {

    private static final ChatPricing PRICING = new ChatPricing(Map.of("claude-sonnet-5-5",
            new ChatPricing.Price(new BigDecimal("2.00"), new BigDecimal("10.00"))));
    private static final String STANDINGS = toolUse("toolu_1", "get_standings", "{\"limit\":5}", "", 1200, 80);

    private final FakeAnthropicServer claude;
    private final FakeMcpServer mcp;
    private final ChatUsage usage = new ChatUsage();
    private final List<String> events = new ArrayList<>();
    private final ChatProgress progress = new ChatProgress() {
        @Override
        public void status(String text) {
            events.add("status:" + text);
        }

        @Override
        public void text(String delta) {
            events.add("text:" + delta);
        }
    };

    SpringAiChatAssistantStreamTest() throws Exception {
        claude = new FakeAnthropicServer();
        mcp = new FakeMcpServer();
    }

    @AfterEach
    void stop() {
        claude.close();
        mcp.close();
    }

    private String ask(ChatRole role, int maxCalls, ChatProgress to) {
        QuestionLimits limits = new QuestionLimits(maxCalls, Duration.ofSeconds(35));
        return new SpringAiChatAssistant(new SpringAiModels("test-key", claude.url(), "claude-sonnet-5-5", 2048),
                PRICING, "claude-sonnet-5-5", limits, limits, mcp.url(), Clock.systemUTC())
                .answer("Where am I?", Optional.empty(), List.of(), "tok", usage, LocalDate.of(2026, 12, 11), role, to);
    }

    private String ask() {
        return ask(ChatRole.MEMBER, 5, progress);
    }

    private String streamedText() {
        return events.stream().filter(e -> e.startsWith("text:")).map(e -> e.substring(5))
                .collect(Collectors.joining());
    }

    private List<String> statuses() {
        return events.stream().filter(e -> e.startsWith("status:")).toList();
    }

    @Test
    void plainAnswer_textArrivesInPieces() {
        claude.reply(text("You are 7th, 普林斯顿.", "end_turn", 10, 2));
        assertThat(ask()).isEqualTo("You are 7th, 普林斯顿.");
        assertThat(events).hasSizeGreaterThan(1).allMatch(e -> e.startsWith("text:"));
        assertThat(streamedText()).isEqualTo("You are 7th, 普林斯顿.");
        assertThat(claude.requests.get(0).path("stream").asBoolean()).isTrue();
    }

    /** Each piece is passed on as Claude writes it, on the caller's thread, not saved up until the end. */
    @Test
    void textArrivesWhileClaudeIsStillWriting() {
        claude.pieceDelayMillis = 100;
        claude.reply(text("x".repeat(50), "end_turn", 10, 2));
        List<Long> arrivals = new ArrayList<>();
        List<Thread> threads = new ArrayList<>();
        ask(ChatRole.MEMBER, 5, new ChatProgress() {
            @Override
            public void status(String text) {
            }

            @Override
            public void text(String delta) {
                arrivals.add(System.nanoTime());
                threads.add(Thread.currentThread());
            }
        });
        long spread = Duration.ofNanos(arrivals.get(arrivals.size() - 1) - arrivals.get(0)).toMillis();
        assertThat(spread).isGreaterThan(500);
        assertThat(threads).containsOnly(Thread.currentThread());
    }

    @Test
    void lookup_statusThenText() {
        claude.reply(STANDINGS, text("You're #7.", "end_turn", 1500, 20));
        assertThat(ask()).isEqualTo("You're #7.");
        assertThat(events.get(0)).isEqualTo("status:Checking standings…");
        assertThat(statuses()).hasSize(1);
        assertThat(streamedText()).isEqualTo("You're #7.");
        assertThat(mcp.count("tools/call")).isEqualTo(1);
        assertThat(usage.toolNames()).containsExactly("get_standings");
    }

    @Test
    void textBeforeLookup_thenStatus() {
        claude.reply(toolUse("toolu_1", "get_standings", "{}", "{\"type\":\"text\",\"text\":\"Let me check.\"},",
                1200, 80), text("You're #7.", "end_turn", 1500, 20));
        assertThat(ask()).isEqualTo("You're #7.");
        int status = events.indexOf("status:Checking standings…");
        assertThat(String.join("", events.subList(0, status)).replace("text:", "")).isEqualTo("Let me check.");
        assertThat(String.join("", events.subList(status + 1, events.size())).replace("text:", ""))
                .isEqualTo("You're #7.");
    }

    /** Claude needs its own thinking back, signature included, after each lookup. */
    @Test
    void secondRequest_carriesThinkingWithSignature() {
        claude.reply(toolUse("toolu_1", "get_standings", "{\"limit\":5}",
                "{\"type\":\"thinking\",\"thinking\":\"a secret plan\",\"signature\":\"sig-abc\"},", 1200, 80),
                text("You're #7.", "end_turn", 1500, 20));
        assertThat(ask()).isEqualTo("You're #7.");
        JsonNode messages = claude.requests.get(1).path("messages");
        JsonNode content = messages.get(messages.size() - 2).path("content");
        assertThat(StreamSupport.stream(content.spliterator(), false).map(b -> b.path("type").asText()))
                .containsExactly("thinking", "tool_use");
        assertThat(content.get(0).path("thinking").asText()).isEqualTo("a secret plan");
        assertThat(content.get(0).path("signature").asText()).isEqualTo("sig-abc");
        assertThat(content.get(1).path("input").path("limit").asInt()).isEqualTo(5);
        assertThat(streamedText()).isEqualTo("You're #7.");
    }

    /** By default Claude's thinking arrives empty, with only a signature: that must go back too. */
    @Test
    void secondRequest_carriesEmptyThinkingWithSignature() {
        claude.reply(toolUse("toolu_1", "get_standings", "{\"limit\":5}",
                "{\"type\":\"thinking\",\"thinking\":\"\",\"signature\":\"sig-abc\"},", 1200, 80),
                text("You're #7.", "end_turn", 1500, 20));
        ask();
        JsonNode messages = claude.requests.get(1).path("messages");
        JsonNode content = messages.get(messages.size() - 2).path("content");
        assertThat(content.get(0).path("type").asText()).isEqualTo("thinking");
        assertThat(content.get(0).path("signature").asText()).isEqualTo("sig-abc");
    }

    @Test
    void thinkingInFinalAnswer_notShown() {
        claude.reply(text("You're #7.", "end_turn", 10, 2).replace("\"content\":[",
                "\"content\":[{\"type\":\"thinking\",\"thinking\":\"a secret plan\",\"signature\":\"sig-abc\"},"));
        assertThat(ask()).isEqualTo("You're #7.");
        assertThat(streamedText()).isEqualTo("You're #7.");
    }

    @Test
    void usageCounted() {
        claude.reply(STANDINGS, text("ok", "end_turn", 1500, 20));
        ask();
        assertThat(usage.inputTokens()).isEqualTo(2700);
        assertThat(usage.outputTokens()).isEqualTo(100);
        assertThat(usage.cost()).isEqualByComparingTo("0.006400");
    }

    @Test
    void cachedUsageCounted() {
        claude.reply(text("ok", "end_turn", 100, 20).replace("\"input_tokens\":100",
                "\"input_tokens\":100,\"cache_creation_input_tokens\":4000,\"cache_read_input_tokens\":8000"));
        ask();
        assertThat(usage.inputTokens()).isEqualTo(12100);
        assertThat(usage.cost()).isEqualByComparingTo("0.012000");
    }

    @Test
    void maxTokensToolCall_notRun() {
        claude.reply(STANDINGS.replace("\"stop_reason\":\"tool_use\"", "\"stop_reason\":\"max_tokens\""));
        assertThat(ask()).isEqualTo(ChatAssistant.TOO_MANY_LOOKUPS);
        assertThat(mcp.count("tools/call")).isZero();
        assertThat(statuses()).isEmpty();
    }

    @Test
    void sixthLookup_tooManyLookups() {
        for (int i = 0; i < 6; i++) {
            claude.reply(STANDINGS);
        }
        assertThat(ask()).isEqualTo(ChatAssistant.TOO_MANY_LOOKUPS);
        assertThat(mcp.count("tools/call")).isEqualTo(5);
        assertThat(statuses()).hasSize(5);
    }

    @Test
    void refusal_cannotHelp() {
        claude.reply(text("Well, I", "refusal", 10, 1));
        assertThat(ask()).isEqualTo(ChatAssistant.CANNOT_HELP);
    }

    @Test
    void memberAdminTool_neverCalled() {
        mcp.listsAdminTool = true;
        claude.reply(toolUse("toolu_1", "admin_create_tournament", "{\"name\":\"X\"}", "", 100, 10),
                text("I can't do that.", "end_turn", 100, 10));
        assertThat(ask()).isEqualTo("I can't do that.");
        assertThat(mcp.count("tools/call")).isZero();
    }

    /** Text that keeps trickling in must not outrun the limit on one call. */
    @Test
    void slowDrip_cutAt20s() {
        claude.pieceDelayMillis = 3000;
        claude.reply(text("x".repeat(60), "end_turn", 10, 2));
        long start = System.nanoTime();
        assertThatThrownBy(this::ask).isInstanceOf(ModelUnavailableException.class);
        assertThat(Duration.ofNanos(System.nanoTime() - start).toSeconds()).isBetween(19L, 23L);
        assertThat(claude.requests).hasSize(1);
        assertThat(events).isNotEmpty();
    }

    @Test
    void connectionCut_modelUnavailable() {
        claude.cutAfterEvents = 4;
        claude.reply(text("You are in seventh place.", "end_turn", 10, 2));
        assertThatThrownBy(this::ask).isInstanceOf(ModelUnavailableException.class);
        assertThat(claude.requests).hasSize(1);
        assertThat(events).isNotEmpty();
    }

    @Test
    void serverError_modelUnavailable() {
        claude.status = 529;
        assertThatThrownBy(this::ask).isInstanceOf(ModelUnavailableException.class);
        assertThat(claude.requests).hasSize(1);
    }

    @Test
    void adminFailsAfterChange_stoppedMessage() {
        mcp.listsAdminTool = true;
        // Only one reply queued: Claude's second call fails.
        claude.reply(toolUse("toolu_1", "admin_create_tournament", "{\"name\":\"X\"}", "", 100, 10));
        assertThat(ask(ChatRole.ADMIN, 15, progress)).startsWith(ChatAssistant.ADMIN_STOPPED)
                .contains("Created tournament TEST Cup");
        assertThat(statuses()).containsExactly("status:Updating the club's records…");
    }

    @Test
    void noProgress_requestNotStreamed() {
        claude.reply(text("Hi.", "end_turn", 10, 2));
        assertThat(ask(ChatRole.MEMBER, 5, null)).isEqualTo("Hi.");
        assertThat(claude.requests.get(0).path("stream").asBoolean()).isFalse();
    }
}
