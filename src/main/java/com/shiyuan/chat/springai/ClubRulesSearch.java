package com.shiyuan.chat.springai;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.DefaultToolDefinition;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.SimpleVectorStore;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * The club rule book as a searchable tool (RAG Stage 6). The store file is exported by PGCRagLab: each chunk's
 * text (starting with its section path), metadata and voyage-4 vector. Only the question is embedded here.
 *
 * <p>Claude decides when to call {@code search_club_rules}; that is the "agentic" part. A failed search never
 * ends the member's question: the tool answers {@link #UNAVAILABLE} and Claude carries on. (The MCP session's
 * error processor can't judge it: it decides by the last MCP HTTP status, which says nothing about Voyage.)
 */
public final class ClubRulesSearch {

    private static final Logger log = LoggerFactory.getLogger(ClubRulesSearch.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    public static final String TOOL_NAME = "search_club_rules";
    public static final String UNAVAILABLE = "Rule search is unavailable right now.";
    public static final String NO_QUERY = "Give a query to search the club rules.";
    public static final String NOTHING_FOUND = "No matching club rules found.";
    static final int TOP_K = 4;

    private static final ToolDefinition DEFINITION = DefaultToolDefinition.builder()
            .name(TOOL_NAME)
            .description("Search the PGC club's own rule book: team play (Red vs Blue, High-Low, 8421 scoring) "
                    + "and the club's game rules (mostly in Chinese). Returns the most relevant sections, numbered "
                    + "[1], [2]..., each starting with its section path. Use it for any question about how the "
                    + "club plays or scores; the query can be English or Chinese.")
            .inputSchema("{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\","
                    + "\"description\":\"What to look up, in the member's words\"}},\"required\":[\"query\"]}")
            .build();

    private final SimpleVectorStore store;

    private ClubRulesSearch(SimpleVectorStore store) {
        this.store = store;
    }

    /** @throws IllegalStateException the file doesn't exist (fail at startup, not at the first question) */
    public static ClubRulesSearch load(Path storeFile, EmbeddingModel queryEmbeddings) {
        if (!Files.isRegularFile(storeFile)) {
            throw new IllegalStateException("club rules store file not found: " + storeFile);
        }
        checkVectors(storeFile, queryEmbeddings.dimensions());
        SimpleVectorStore store = SimpleVectorStore.builder(queryEmbeddings).build();
        store.load(storeFile.toFile());
        return new ClubRulesSearch(store);
    }

    /**
     * The file must have chunks, and their vectors must be the size the query model makes: otherwise every
     * search would fail (or find nothing) while the server looks healthy. The file is SimpleVectorStore's JSON:
     * {id: {text, embedding, metadata}}.
     */
    private static void checkVectors(Path storeFile, int dimensions) {
        JsonNode root;
        try {
            root = JSON.readTree(storeFile.toFile());
        } catch (java.io.IOException e) {
            throw new IllegalStateException("club rules store file unreadable: " + storeFile, e);
        }
        if (root == null || root.isEmpty()) {
            throw new IllegalStateException("club rules store file has no chunks: " + storeFile);
        }
        for (JsonNode chunk : root) {
            int size = chunk.path("embedding").size();
            if (size != dimensions) {
                throw new IllegalStateException("club rules store file " + storeFile + " has vectors of size " + size
                        + ", but the query model makes " + dimensions + ": re-export it with the same model");
            }
        }
    }

    public ToolCallback tool() {
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return DEFINITION;
            }

            @Override
            public String call(String toolInput) {
                return search(query(toolInput));
            }
        };
    }

    String search(String query) {
        if (query.isBlank()) {
            return NO_QUERY;
        }
        List<Document> hits;
        try {
            hits = store.similaritySearch(SearchRequest.builder().query(query).topK(TOP_K).build());
        } catch (RuntimeException e) {
            log.warn("club rules search failed: {}", e.getClass().getSimpleName());
            return UNAVAILABLE;
        }
        if (hits.isEmpty()) {
            return NOTHING_FOUND;
        }
        return IntStream.range(0, hits.size())
                .mapToObj(i -> "[" + (i + 1) + "] " + hits.get(i).getText())
                .collect(Collectors.joining("\n\n"));
    }

    private static String query(String toolInput) {
        try {
            JsonNode q = JSON.readTree(toolInput == null ? "" : toolInput).path("query");
            return q.isTextual() ? q.asText().strip() : "";
        } catch (Exception notJson) {
            return "";
        }
    }
}
