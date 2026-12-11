package com.shiyuan.chat.springai;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;

/** A loopback stand-in for the Anthropic Messages API: records requests, replies from a queue. */
final class FakeAnthropicServer implements AutoCloseable {

    private static final ObjectMapper JSON = new ObjectMapper();

    final List<JsonNode> requests = new CopyOnWriteArrayList<>();
    final List<String> apiKeys = new CopyOnWriteArrayList<>();
    final Deque<String> replies = new ArrayDeque<>();
    volatile int status = 200;
    volatile long delayMillis = 0;
    /** Streamed replies only: the wait before each event, and how many to send before dropping the connection. */
    volatile long pieceDelayMillis = 0;
    volatile int cutAfterEvents = -1;
    private final HttpServer http;

    FakeAnthropicServer() throws IOException {
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/v1/messages", ex -> {
            JsonNode request = JSON.readTree(ex.getRequestBody());
            requests.add(request);
            apiKeys.add(ex.getRequestHeaders().getFirst("x-api-key"));
            if (delayMillis > 0) {
                try {
                    Thread.sleep(delayMillis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            String reply;
            synchronized (replies) {
                reply = replies.poll();
            }
            if (status == 200 && reply != null && request.path("stream").asBoolean()) {
                stream(ex, reply);
                return;
            }
            byte[] body = (status == 200 && reply != null ? reply
                    : "{\"type\":\"error\",\"error\":{\"type\":\"overloaded_error\",\"message\":\"busy\"}}")
                    .getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(status == 200 && reply == null ? 500 : status, body.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        });
        http.start();
    }

    /** Sends a whole reply the way Claude streams one: the same blocks, in small pieces. */
    private void stream(com.sun.net.httpserver.HttpExchange ex, String reply) throws IOException {
        List<String> events = events(JSON.readTree(reply));
        ex.getResponseHeaders().add("Content-Type", "text/event-stream");
        ex.sendResponseHeaders(200, 0);
        OutputStream out = ex.getResponseBody();
        try {
            for (int i = 0; i < events.size(); i++) {
                if (i == cutAfterEvents) {
                    return; // the body is left unfinished: the client sees a dropped connection
                }
                if (pieceDelayMillis > 0) {
                    Thread.sleep(pieceDelayMillis);
                }
                String name = JSON.readTree(events.get(i)).path("type").asText();
                out.write(("event: " + name + "\ndata: " + events.get(i) + "\n\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
            out.close();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            ex.close();
        }
    }

    private static List<String> events(JsonNode reply) {
        List<String> out = new java.util.ArrayList<>();
        ObjectNode start = reply.deepCopy();
        start.putArray("content");
        start.putNull("stop_reason");
        ((ObjectNode) start.path("usage")).put("output_tokens", 1);
        out.add("{\"type\":\"message_start\",\"message\":" + start + "}");
        int index = 0;
        for (JsonNode block : reply.path("content")) {
            ObjectNode empty = block.deepCopy();
            List<String> deltas = new java.util.ArrayList<>();
            switch (block.path("type").asText()) {
                case "text" -> {
                    empty.put("text", "");
                    pieces(block.path("text").asText()).forEach(t -> deltas.add(delta("text_delta", "text", t)));
                }
                case "thinking" -> {
                    empty.put("thinking", "").put("signature", "");
                    pieces(block.path("thinking").asText())
                            .forEach(t -> deltas.add(delta("thinking_delta", "thinking", t)));
                    deltas.add(delta("signature_delta", "signature", block.path("signature").asText()));
                }
                default -> {
                    empty.putObject("input");
                    pieces(block.path("input").toString())
                            .forEach(t -> deltas.add(delta("input_json_delta", "partial_json", t)));
                }
            }
            out.add("{\"type\":\"content_block_start\",\"index\":" + index + ",\"content_block\":" + empty + "}");
            for (String d : deltas) {
                out.add("{\"type\":\"content_block_delta\",\"index\":" + index + ",\"delta\":" + d + "}");
            }
            out.add("{\"type\":\"content_block_stop\",\"index\":" + index + "}");
            index++;
        }
        out.add("{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":" + reply.path("stop_reason")
                + ",\"stop_sequence\":null},\"usage\":{\"output_tokens\":" + reply.path("usage").path("output_tokens")
                + "}}");
        out.add("{\"type\":\"message_stop\"}");
        return out;
    }

    private static List<String> pieces(String text) {
        List<String> out = new java.util.ArrayList<>();
        for (int i = 0; i < text.length(); i += 5) {
            out.add(text.substring(i, Math.min(text.length(), i + 5)));
        }
        return out;
    }

    private static String delta(String type, String field, String value) {
        return JSON.createObjectNode().put("type", type).put(field, value).toString();
    }

    String url() {
        return "http://127.0.0.1:" + http.getAddress().getPort();
    }

    void reply(String... json) {
        synchronized (replies) {
            replies.addAll(List.of(json));
        }
    }

    @Override
    public void close() {
        http.stop(0);
    }

    static String toolUse(String id, String tool, String inputJson, String extraBlocks, int in, int out) {
        return """
                {"id":"msg_%s","type":"message","role":"assistant","model":"claude-sonnet-5-5",
                 "content":[%s{"type":"tool_use","id":"%s","name":"%s","input":%s}],
                 "stop_reason":"tool_use","stop_sequence":null,
                 "usage":{"input_tokens":%d,"output_tokens":%d}}"""
                .formatted(id, extraBlocks, id, tool, inputJson, in, out);
    }

    static String text(String text, String stopReason, int in, int out) {
        return """
                {"id":"msg_t","type":"message","role":"assistant","model":"claude-sonnet-5-5",
                 "content":[{"type":"text","text":%s}],
                 "stop_reason":"%s","stop_sequence":null,
                 "usage":{"input_tokens":%d,"output_tokens":%d}}"""
                .formatted(quote(text), stopReason, in, out);
    }

    private static String quote(String s) {
        try {
            return JSON.writeValueAsString(s);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
