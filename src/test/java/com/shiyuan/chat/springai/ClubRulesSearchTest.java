package com.shiyuan.chat.springai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.vectorstore.SimpleVectorStore;

class ClubRulesSearchTest {

    /** Fixed 3-number vectors by keyword: enough to know which chunk is closest. Can be made to fail. */
    static class FakeEmbeddings implements EmbeddingModel {
        static final Map<String, float[]> BY_WORD = Map.of(
                "8421", new float[] {1, 0, 0},
                "High-Low", new float[] {0, 1, 0},
                "lost ball", new float[] {0, 0, 1},
                "pace", new float[] {0.7f, 0.7f, 0},
                "dress", new float[] {0, 0.7f, 0.7f});
        final List<String> queries = new ArrayList<>();
        boolean fail;

        static float[] vector(String text) {
            return BY_WORD.entrySet().stream().filter(e -> text.contains(e.getKey())).map(Map.Entry::getValue)
                    .findFirst().orElse(new float[] {0.5f, 0.5f, 0.5f});
        }

        @Override
        public float[] embed(String query) {
            queries.add(query);
            if (fail) {
                throw new IllegalStateException("Voyage embeddings: HTTP 401");
            }
            return vector(query);
        }

        @Override
        public float[] embed(Document document) {
            return vector(document.getText());
        }

        @Override
        public EmbeddingResponse call(EmbeddingRequest request) {
            List<Embedding> out = new ArrayList<>();
            for (String t : request.getInstructions()) {
                out.add(new Embedding(vector(t), out.size()));
            }
            return new EmbeddingResponse(out);
        }

        @Override
        public int dimensions() {
            return 3;
        }
    }

    /** A five-chunk rule book saved to a file, as the lab exports it. */
    static Path storeFile(Path dir) {
        SimpleVectorStore store = SimpleVectorStore.builder(new FakeEmbeddings()).build();
        store.add(List.of(
                new Document("Rules > 8421\nA birdie is worth 8 points."),
                new Document("Rules > High-Low\nLow ball and high ball each win a point."),
                new Document("Game rules > lost ball\nOne penalty stroke."),
                new Document("Etiquette > pace\nKeep up with the group ahead."),
                new Document("Etiquette > dress\nCollared shirts.")));
        Path file = dir.resolve("club-rules.json");
        store.save(file.toFile());
        return file;
    }

    @TempDir
    Path dir;

    private final FakeEmbeddings embeddings = new FakeEmbeddings();

    private ToolCallback tool() {
        return ClubRulesSearch.load(storeFile(dir), embeddings).tool();
    }

    @Test
    void search_returnsTopFourNumbered() {
        String reply = tool().call("{\"query\":\"8421 birdie\"}");
        assertThat(reply).startsWith("[1] Rules > 8421\nA birdie is worth 8 points.");
        assertThat(reply).contains("[4] ").doesNotContain("[5] ");
        assertThat(embeddings.queries).containsExactly("8421 birdie");
    }

    /**
     * The store file the lab exported with Spring AI 1.1.8 (production's file today) still loads and searches after
     * the Spring AI 2 upgrade. Fixture copies 1.1.8's on-disk layout exactly, with made-up text.
     */
    @Test
    void storeFileFromSpringAi1_loads() throws Exception {
        Path fixture = Path.of(getClass().getResource("/stores/spring-ai-1.1.8-store.json").toURI());
        String reply = ClubRulesSearch.load(fixture, embeddings).tool().call("{\"query\":\"lost ball\"}");
        assertThat(reply).startsWith("[1] Game rules > lost ball\n\nOne penalty stroke.").contains("[3] ");
    }

    @Test
    void searchFailure_returnsUnavailable() {
        embeddings.fail = true;
        assertThat(tool().call("{\"query\":\"8421\"}")).isEqualTo(ClubRulesSearch.UNAVAILABLE);
    }

    @Test
    void blankQuery_noEmbeddingCall() {
        ToolCallback tool = tool();
        assertThat(tool.call("{\"query\":\"  \"}")).isEqualTo(ClubRulesSearch.NO_QUERY);
        assertThat(tool.call("{}")).isEqualTo(ClubRulesSearch.NO_QUERY);
        assertThat(tool.call("not json")).isEqualTo(ClubRulesSearch.NO_QUERY);
        assertThat(embeddings.queries).isEmpty();
    }

    @Test
    void missingStoreFile_failsNamingThePath() {
        Path missing = dir.resolve("nope.json");
        assertThatThrownBy(() -> ClubRulesSearch.load(missing, embeddings))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(missing.toString());
    }

    /** A store embedded with another model size would make every search fail; say so at startup. */
    @Test
    void storeOfOtherDimension_failsAtLoad() {
        Path file = storeFile(dir); // 3-number vectors
        EmbeddingModel fourDims = new FakeEmbeddings() {
            @Override
            public int dimensions() {
                return 4;
            }
        };
        assertThatThrownBy(() -> ClubRulesSearch.load(file, fourDims))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(file.toString()).hasMessageContaining("3").hasMessageContaining("4");
    }

    @Test
    void emptyStore_failsAtLoad() throws Exception {
        Path file = dir.resolve("empty.json");
        java.nio.file.Files.writeString(file, "{}");
        assertThatThrownBy(() -> ClubRulesSearch.load(file, embeddings))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no chunks");
    }

    @Test
    void toolDefinition_nameAndSchema() {
        var def = tool().getToolDefinition();
        assertThat(def.name()).isEqualTo("search_club_rules");
        assertThat(def.inputSchema()).contains("\"query\"").contains("\"required\":[\"query\"]");
        assertThat(def.description()).contains("rule");
    }
}
