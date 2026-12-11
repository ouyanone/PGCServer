package com.shiyuan.chat.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;

import com.shiyuan.chat.ChatPricing;
import com.shiyuan.chat.ChatRole;
import com.shiyuan.chat.ChatUsage;
import com.shiyuan.chat.PlayerRef;
import com.shiyuan.chat.QuestionLimits;
import com.shiyuan.chat.springai.ChatProgress;
import com.shiyuan.chat.springai.ClubRulesSearch;
import com.shiyuan.chat.springai.SpringAiChatAssistant;
import com.shiyuan.chat.springai.SpringAiModels;
import com.shiyuan.chat.springai.VoyageEmbeddingModel;

/**
 * The agent eval on fixed data: the real Spring AI assistant, real Claude and the real rules search (Voyage +
 * the lab's store file), against {@link EvalMcpServer}'s real tool list and fictional club. Costs about $1.
 *
 * <p>Run: {@code mvn test -Deval.exclude= -Dgroups=eval -Dtest=AgentEvalTest}; add {@code -Deval.promote=true}
 * to make this run the baseline, {@code -Deval.stream=true} for streaming, {@code -Deval.model=...} for another model, {@code -Deval.repeat=3} to see how often each question passes.
 */
@Tag("eval")
class AgentEvalTest {

    /** -Deval.model=claude-haiku-5-5 tries another model. */
    static final String MODEL = System.getProperty("eval.model", "claude-sonnet-5-5");
    static final Map<String, ChatPricing.Price> PRICES = Map.of(
            "claude-sonnet-5-5", new ChatPricing.Price(new BigDecimal("2.00"), new BigDecimal("10.00")),
            "claude-sonnet-5", new ChatPricing.Price(new BigDecimal("2.00"), new BigDecimal("10.00")),
            "claude-haiku-5-5", new ChatPricing.Price(new BigDecimal("0.10"), new BigDecimal("0.50")));
    /** -Deval.stream=true takes the streaming path. */
    static final ChatProgress PROGRESS = !Boolean.getBoolean("eval.stream") ? null : new ChatProgress() {
        @Override
        public void status(String text) {
        }

        @Override
        public void text(String delta) {
        }
    };
    static final Path STORE = Path.of("/Users/ouyan/Documents/pgc-ai/PGCRagLab/store/club-rules.json");
    static final Path RESULTS = Path.of("eval-results");
    static final Path BASELINE = RESULTS.resolve("agent-baseline.json");
    static final PlayerRef ME = new PlayerRef(101, "Sam Rivera");
    static final LocalDate TODAY = LocalDate.of(2026, 12, 7);
    /** Gap between rules searches, from Voyage's free-tier limit; override with -Deval.paceSeconds=0 if paid. */
    static final Duration PACE = Duration.ofSeconds(Long.getLong("eval.paceSeconds", 35));

    @Test
    void agentEval() {
        String anthropicKey = System.getenv("ANTHROPIC_API_KEY");
        String voyageKey = System.getenv("VOYAGE_API_KEY");
        assertThat(anthropicKey).as("ANTHROPIC_API_KEY must be set (source ~/.zshrc)").isNotBlank();
        assertThat(voyageKey).as("VOYAGE_API_KEY must be set (source ~/.zshrc)").isNotBlank();
        int repeat = Integer.getInteger("eval.repeat", 1);

        ChatPricing pricing = new ChatPricing(PRICES);
        QuestionLimits limits = new QuestionLimits(5, Duration.ofSeconds(35));
        // Voyage's free tier allows about 3 requests a minute: wait between questions, never inside a search.
        PacedEmbeddingModel voyage = new PacedEmbeddingModel(
                new VoyageEmbeddingModel(VoyageEmbeddingModel.URL, voyageKey, "voyage-4"), PACE, Instant::now);
        ToolCallback rules = ClubRulesSearch.load(STORE, voyage).tool();
        List<AgentCase> cases = AgentCase.load("eval/agent-questions.json");

        List<AgentScorer.Scored> first = new ArrayList<>();
        Map<String, Integer> passes = new LinkedHashMap<>();
        try (EvalMcpServer mcp = new EvalMcpServer()) {
            SpringAiChatAssistant assistant = new SpringAiChatAssistant(
                    new SpringAiModels(anthropicKey, "", MODEL, 2048), pricing, MODEL, limits, limits, mcp.url(),
                    Clock.systemUTC(), rules);
            for (int round = 0; round < repeat; round++) {
                for (AgentCase c : cases) {
                    sleep(voyage.waitBeforeNext());
                    AgentScorer.Scored s = ask(assistant, c);
                    if (round == 0) {
                        first.add(s);
                    }
                    passes.merge(c.id(), s.passed() ? 1 : 0, Integer::sum);
                }
            }
        }

        String label = "agent-" + (PROGRESS == null ? "" : "stream-")
                + (MODEL.equals("claude-sonnet-5-5") ? "" : MODEL + "-") + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"));
        AgentReport.Summary summary = AgentReport.summarise(label, first);
        AgentReport.save(RESULTS, label, summary, first);
        print(summary, first, repeat > 1 ? passes : null, repeat);

        if (Boolean.getBoolean("eval.promote")) {
            AgentReport.promote(BASELINE, summary, first);
            System.out.println("Promoted to baseline: " + BASELINE);
            return;
        }
        if (AgentReport.baseline(BASELINE).isEmpty()) {
            System.out.println("No baseline yet: not gated. Promote a good run with -Deval.promote=true.");
            return;
        }
        assertThat(AgentReport.gate(summary, first, BASELINE)).as("agent eval gate").isEmpty();
    }

    private static AgentScorer.Scored ask(SpringAiChatAssistant assistant, AgentCase c) {
        ChatUsage usage = new ChatUsage();
        long t0 = System.nanoTime();
        String answer;
        try {
            answer = assistant.answer(c.question(), Optional.of(ME), List.of(), "eval-token", usage, TODAY,
                    ChatRole.MEMBER, PROGRESS);
        } catch (RuntimeException e) {
            return AgentScorer.failed(c, e.getClass().getSimpleName(), (System.nanoTime() - t0) / 1_000_000);
        }
        return AgentScorer.score(c, answer, usage.toolNames(), usage, (System.nanoTime() - t0) / 1_000_000, false);
    }

    private static void sleep(Duration d) {
        try {
            Thread.sleep(d);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static void print(AgentReport.Summary s, List<AgentScorer.Scored> rows, Map<String, Integer> passes,
                              int repeat) {
        System.out.printf("%n=== %s: %d / %d passed, %d tool calls, %d in / %d out tokens, $%s, %d s ===%n",
                s.label(), s.passed(), s.questions(), s.toolCalls(), s.inputTokens(), s.outputTokens(),
                s.cost().toPlainString(), s.millis() / 1000);
        s.byCategory().forEach((cat, c) -> System.out.printf("  %-12s %d / %d%n", cat, c[0], c[1]));
        for (AgentScorer.Scored r : rows) {
            System.out.printf("%s %-5s tools=%s%s%s%s%s%n", r.passed() ? "PASS" : "FAIL", r.c().id(), r.tools(),
                    r.missing().isEmpty() ? "" : " missing=" + r.missing(),
                    r.violations().isEmpty() ? "" : " FORBIDDEN=" + r.violations(),
                    Boolean.FALSE.equals(r.factsOk()) ? " facts=no" : "",
                    (r.languageOk() ? "" : " language=wrong") + (r.searchDown() ? " SEARCH-DOWN" : "")
                            + (r.failed() ? " FAILED" : ""));
            if (passes != null) {
                System.out.printf("        passed %d of %d runs%n", passes.get(r.c().id()), repeat);
            }
        }
    }
}
