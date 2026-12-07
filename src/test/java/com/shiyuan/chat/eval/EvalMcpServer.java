package com.shiyuan.chat.eval;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

/**
 * The agent eval's stand-in for the club's MCP server: the real member tool list (exported from PGCSpringMCP into
 * {@code eval/mcp-tools.json}) and a small fictional club ({@code eval/mcp-data/<tool>.json}). Speaks the same MCP
 * subset as {@code FakeMcpServer}: initialize, notifications, tools/list, tools/call.
 *
 * <p>A data file is either the tool's answer as is, or {@code {"byArg": "<argument>", "values": {...},
 * "default": ...}} to answer by one argument (lower-cased), e.g. find_player by name. A tool without a data file
 * answers an MCP error result.
 */
public final class EvalMcpServer implements AutoCloseable {

    private static final ObjectMapper JSON = new ObjectMapper();
    static final String NO_DATA = "No fixed data for this tool in the eval.";

    private final HttpServer http;
    private final JsonNode toolList;
    private final List<String> calledTools = new CopyOnWriteArrayList<>();

    public EvalMcpServer() {
        toolList = resource("eval/mcp-tools.json");
        try {
            http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        http.createContext("/mcp", exchange -> {
            if (!"POST".equals(exchange.getRequestMethod())) { // GET stream / DELETE session
                exchange.sendResponseHeaders(405, -1);
                exchange.close();
                return;
            }
            JsonNode req = JSON.readTree(exchange.getRequestBody());
            if (!req.has("id")) { // a notification
                exchange.sendResponseHeaders(202, -1);
                exchange.close();
                return;
            }
            String result = switch (req.path("method").asText()) {
                case "initialize" -> """
                        {"protocolVersion":"2025-06-18","capabilities":{"tools":{}},
                         "serverInfo":{"name":"eval","version":"0"}}""";
                case "tools/list" -> "{\"tools\":" + toolList.path("tools") + "}";
                case "tools/call" -> call(req.path("params"));
                default -> null;
            };
            String body = result == null
                    ? "{\"jsonrpc\":\"2.0\",\"id\":" + req.get("id") + ",\"error\":{\"code\":-32601,\"message\":\"no such method\"}}"
                    : "{\"jsonrpc\":\"2.0\",\"id\":" + req.get("id") + ",\"result\":" + result + "}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        http.start();
    }

    private String call(JsonNode params) throws IOException {
        String name = params.path("name").asText();
        calledTools.add(name);
        JsonNode data = optionalResource("eval/mcp-data/" + name + ".json");
        if (data == null) {
            return result(NO_DATA, true);
        }
        if (data.has("byArg")) {
            String arg = params.path("arguments").path(data.path("byArg").asText()).asText().toLowerCase();
            JsonNode value = data.path("values").path(arg);
            data = value.isMissingNode() ? data.path("default") : value;
        }
        return result(JSON.writeValueAsString(data), false);
    }

    private static String result(String text, boolean isError) throws IOException {
        return "{\"content\":[{\"type\":\"text\",\"text\":" + JSON.writeValueAsString(text) + "}],\"isError\":"
                + isError + "}";
    }

    public String url() {
        return "http://127.0.0.1:" + http.getAddress().getPort() + "/mcp";
    }

    /** Every tools/call received, in order (diagnostic; the eval scores from ChatUsage.toolNames()). */
    public List<String> calledTools() {
        return List.copyOf(calledTools);
    }

    @Override
    public void close() {
        http.stop(0);
    }

    private static JsonNode resource(String path) {
        JsonNode node = optionalResource(path);
        if (node == null) {
            throw new IllegalStateException("missing test resource " + path);
        }
        return node;
    }

    private static JsonNode optionalResource(String path) {
        try (InputStream in = EvalMcpServer.class.getClassLoader().getResourceAsStream(path)) {
            return in == null ? null : JSON.readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
