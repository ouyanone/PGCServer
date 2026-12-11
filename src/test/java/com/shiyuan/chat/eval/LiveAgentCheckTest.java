package com.shiyuan.chat.eval;

import static org.assertj.core.api.Assumptions.assumeThat;

import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The live check: a few read-only questions through the owner's local PGCServer (real MCP data, real sign-in).
 * The owner signs in as an admin, so any admin_ tool is a failure. The endpoint sends the member's recent chats
 * with each question; the off-topic question runs first so it can't follow a rules answer. A smoke check, not a
 * gate: answers about live data are shown for the owner to read.
 *
 * <p>Run: start the local server (PROGRESS STEP75), sign in, put the JSESSIONID cookie value in PGC_EVAL_SESSION,
 * then {@code mvn test -Deval.exclude= -Dgroups=eval -Dtest=LiveAgentCheckTest}. Uses 5 of the 30 daily questions.
 * Add {@code -Deval.chatPath=/webapi/chat} for the SDK edition: it has no rule-book tool and doesn't report tools, so
 * only the questions that don't need the rule book run there, scored on their answers.
 */
@Tag("eval")
class LiveAgentCheckTest {

    static final Path RESULTS = Path.of("eval-results", "live"); // gitignored: real member data
    static final long PACE_SECONDS = Long.getLong("eval.paceSeconds", 35);
    static final String CHAT_PATH = System.getProperty("eval.chatPath", LiveChatClient.PATH);

    private static void pause() {
        try {
            Thread.sleep(PACE_SECONDS * 1000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    @Test
    void liveCheck() {
        String session = System.getenv("PGC_EVAL_SESSION");
        assumeThat(session).as("PGC_EVAL_SESSION not set: live check skipped").isNotBlank();
        LiveChatClient client = new LiveChatClient("http://localhost:8080", session, CHAT_PATH);
        boolean springEdition = CHAT_PATH.equals(LiveChatClient.PATH);

        List<AgentScorer.Scored> rows = new ArrayList<>();
        List<AgentCase> cases = AgentCase.load("eval/live-questions.json").stream()
                .filter(c -> springEdition || !c.mustCall().contains("search_club_rules")).toList();
        for (AgentCase c : cases) {
            if (c != cases.get(0)) {
                pause(); // Voyage's free tier: about 3 searches a minute (first live run lost live-n to a 429)
            }
            long t0 = System.nanoTime();
            LiveChatClient.Reply reply = client.ask(c.question());
            rows.add(LiveChatClient.score(c, reply, (System.nanoTime() - t0) / 1_000_000));
        }
        String label = "live-" + (springEdition ? "spring-" : "sdk-") + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"));
        AgentReport.Summary s = AgentReport.summarise(label, rows);
        AgentReport.save(RESULTS, label, s, rows);

        System.out.printf("%n=== %s (ran as admin; chat history included): %d / %d passed ===%n", label, s.passed(),
                s.questions());
        for (AgentScorer.Scored r : rows) {
            System.out.printf("%s %-7s tools=%s%s%s%n    %s%n", r.passed() ? "PASS" : "FAIL", r.c().id(), r.tools(),
                    r.missing().isEmpty() ? "" : " missing=" + r.missing(),
                    r.violations().isEmpty() ? "" : " FORBIDDEN=" + r.violations(),
                    r.answer().replace("\n", " "));
        }
        System.out.println("Report: " + RESULTS.resolve(label + ".md"));
    }
}
