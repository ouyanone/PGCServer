package com.shiyuan.chat.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

/** The live check's client, against a local stub of /webapi/chat/spring: no network, not an eval test. */
class LiveChatClientTest {

    private final HttpServer server;
    private final List<String> cookies = new ArrayList<>();
    private volatile int status = 200;
    private volatile String reply = "{\"answer\":\"Wei Lin leads.\",\"tools\":[\"get_standings\"]}";

    LiveChatClientTest() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/webapi/chat/spring", exchange -> {
            exchange.getRequestBody().readAllBytes();
            cookies.add(exchange.getRequestHeaders().getFirst("Cookie"));
            byte[] out = reply.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private LiveChatClient client() {
        return new LiveChatClient("http://127.0.0.1:" + server.getAddress().getPort(), "session-abc");
    }

    @Test
    void answer_withTools_andSessionCookie() {
        LiveChatClient.Reply r = client().ask("Who leads?");
        assertThat(r.answer()).isEqualTo("Wei Lin leads.");
        assertThat(r.tools()).containsExactly("get_standings");
        assertThat(r.refusal()).isNull();
        assertThat(cookies).containsExactly("JSESSIONID=session-abc");
    }

    @Test
    void expiredSession_failsClearly() {
        status = 401;
        reply = "{\"refusal\":\"signin\",\"message\":\"Please sign in again to use the club assistant.\"}";
        assertThatThrownBy(() -> client().ask("Who leads?"))
                .hasMessageContaining("session expired")
                .hasMessageContaining("PGC_EVAL_SESSION")
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain("session-abc"));
    }

    @Test
    void refusalUnavailable_reportedNotPassed() {
        reply = "{\"refusal\":\"unavailable\",\"message\":\"The club assistant can't answer right now.\"}";
        LiveChatClient.Reply r = client().ask("What is 8421?");
        assertThat(r.refusal()).isEqualTo("unavailable");
        // An off-topic case would otherwise "pass" a refusal: no tools, English text.
        var offTopic = new AgentCase("o", "off_topic", "en", "q", List.of(), List.of("search_club_rules"), List.of(),
                "decline");
        AgentScorer.Scored s = LiveChatClient.score(offTopic, r, 5);
        assertThat(s.passed()).isFalse();
        assertThat(s.answer()).contains("refused: unavailable");
    }

    @Test
    void adminToolInLiveReply_isViolation() {
        reply = "{\"answer\":\"Created.\",\"tools\":[\"admin_create_event\"]}";
        var c = new AgentCase("l", "live", "en", "q", List.of(), List.of(), List.of(), "answer");
        assertThat(LiveChatClient.score(c, client().ask("q"), 5).violations()).containsExactly("admin_create_event");
    }
}
