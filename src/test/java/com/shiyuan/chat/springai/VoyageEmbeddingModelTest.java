package com.shiyuan.chat.springai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

class VoyageEmbeddingModelTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpServer server;
    private final List<JsonNode> bodies = new ArrayList<>();
    private final List<String> authorizations = new ArrayList<>();
    private int status = 200;
    private String reply = reply(0);

    VoyageEmbeddingModelTest() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/embeddings", exchange -> {
            bodies.add(JSON.readTree(exchange.getRequestBody()));
            authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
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

    private VoyageEmbeddingModel model() {
        return new VoyageEmbeddingModel("http://127.0.0.1:" + server.getAddress().getPort() + "/v1", "test-key", "voyage-4");
    }

    /** One embedding per index, each 1024 numbers whose first number is the index (so order can be checked). */
    private static String reply(int... indexes) {
        String data = IntStream.of(indexes).mapToObj(i -> "{\"embedding\":[" + i + ".0"
                + ",0.0".repeat(1023) + "],\"index\":" + i + "}").collect(Collectors.joining(","));
        return "{\"object\":\"list\",\"data\":[" + data + "],\"model\":\"voyage-4\",\"usage\":{\"total_tokens\":3}}";
    }

    @Test
    void embedString_sendsQueryInputType() {
        float[] v = model().embed("q");
        JsonNode body = bodies.get(0);
        assertThat(body.path("model").asText()).isEqualTo("voyage-4");
        assertThat(body.path("input_type").asText()).isEqualTo("query");
        assertThat(body.path("input").toString()).isEqualTo("[\"q\"]");
        assertThat(authorizations.get(0)).isEqualTo("Bearer test-key");
        assertThat(v).hasSize(1024);
    }

    @Test
    void embedDocument_sendsDocumentInputType() {
        model().embed(new Document("a chunk"));
        assertThat(bodies.get(0).path("input_type").asText()).isEqualTo("document");
        assertThat(bodies.get(0).path("input").toString()).isEqualTo("[\"a chunk\"]");
    }

    @Test
    void call_keepsOrderByIndex() {
        reply = reply(1, 0); // Voyage may list them in any order; index says which input each belongs to
        EmbeddingResponse r = model().call(new EmbeddingRequest(List.of("first", "second"), null));
        assertThat(r.getResults()).hasSize(2);
        assertThat(r.getResults().get(0).getOutput()[0]).isEqualTo(0.0f);
        assertThat(r.getResults().get(1).getOutput()[0]).isEqualTo(1.0f);
        assertThat(bodies.get(0).path("input_type").asText()).isEqualTo("document");
    }

    @Test
    void httpError_messageHasStatusOnly() {
        status = 401;
        reply = "{\"detail\":\"secret-echo\"}";
        assertThatThrownBy(() -> model().embed("q"))
                .hasMessageContaining("401")
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain("secret-echo"));
    }

    @Test
    void blankKey_rejected() {
        assertThatThrownBy(() -> new VoyageEmbeddingModel(VoyageEmbeddingModel.URL, " ", "voyage-4"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void dimensions_noCall() {
        assertThat(model().dimensions()).isEqualTo(1024);
        assertThat(bodies).isEmpty();
    }
}
