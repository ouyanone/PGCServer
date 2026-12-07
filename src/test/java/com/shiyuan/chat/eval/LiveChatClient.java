package com.shiyuan.chat.eval;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shiyuan.chat.ChatUsage;

/**
 * The live check's client: posts a question to the local PGCServer's Spring AI chat endpoint with the owner's
 * session cookie. The cookie value never appears in messages or reports.
 */
final class LiveChatClient {

    static final String PATH = "/webapi/chat/spring";
    private static final ObjectMapper JSON = new ObjectMapper();

    /** The reply: an answer with the tools that ran, or a refusal code. */
    record Reply(String answer, String refusal, List<String> tools) {}

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final String baseUrl;
    private final String session;

    LiveChatClient(String baseUrl, String session) {
        this.baseUrl = baseUrl;
        this.session = session;
    }

    Reply ask(String question) {
        HttpResponse<String> response;
        try {
            response = http.send(HttpRequest.newBuilder(URI.create(baseUrl + PATH))
                    .timeout(Duration.ofSeconds(90))
                    .header("Content-Type", "application/json")
                    .header("Cookie", "JSESSIONID=" + session)
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(Map.of("question", question))))
                    .build(), HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new IllegalStateException("local server not reachable at " + baseUrl + ": " + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
        if (response.statusCode() == 401 || response.statusCode() == 403) {
            throw new IllegalStateException("session expired (HTTP " + response.statusCode()
                    + "): sign in to the local server again and update PGC_EVAL_SESSION");
        }
        try {
            JsonNode body = JSON.readTree(response.body());
            List<String> tools = new ArrayList<>();
            body.path("tools").forEach(t -> tools.add(t.asText()));
            return new Reply(body.path("answer").isTextual() ? body.path("answer").asText() : null,
                    body.path("refusal").isTextual() ? body.path("refusal").asText() : null, tools);
        } catch (IOException e) {
            throw new IllegalStateException("unexpected reply from " + PATH + " (HTTP " + response.statusCode() + ")");
        }
    }

    /** Scores a live reply: admin_ tools are always forbidden; a refusal never passes. */
    static AgentScorer.Scored score(AgentCase c, Reply r, long millis) {
        if (r.refusal() != null) {
            String text = "[refused: " + r.refusal() + "]";
            return new AgentScorer.Scored(c, text, List.of(), false, List.of("(refused: " + r.refusal() + ")"),
                    List.of(), null, false, 0, 0, java.math.BigDecimal.ZERO, millis);
        }
        return AgentScorer.score(c, r.answer(), r.tools(), new ChatUsage(), millis, true);
    }
}
