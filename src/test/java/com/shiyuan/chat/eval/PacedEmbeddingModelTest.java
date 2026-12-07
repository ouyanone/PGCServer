package com.shiyuan.chat.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

/** Pacing for Voyage's free tier (about 3 requests a minute): how long to wait before the next question. */
class PacedEmbeddingModelTest {

    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-07T12:00:00Z"));

    private final EmbeddingModel inner = new EmbeddingModel() {
        @Override
        public EmbeddingResponse call(EmbeddingRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public float[] embed(String text) {
            return new float[] {1, 0};
        }

        @Override
        public float[] embed(Document document) {
            return new float[] {1, 0};
        }
    };

    private final PacedEmbeddingModel paced = new PacedEmbeddingModel(inner, Duration.ofSeconds(25), now::get);

    @Test
    void noSearchYet_noWait() {
        assertThat(paced.waitBeforeNext()).isZero();
    }

    @Test
    void justSearched_waitsTheRest() {
        paced.embed("birdie");
        now.set(now.get().plusSeconds(10));
        assertThat(paced.waitBeforeNext()).isEqualTo(Duration.ofSeconds(15));
    }

    @Test
    void searchedLongAgo_noWait() {
        paced.embed("birdie");
        now.set(now.get().plusSeconds(40));
        assertThat(paced.waitBeforeNext()).isZero();
    }

    @Test
    void delegatesAndKeepsDimensions() {
        assertThat(paced.embed("x")).containsExactly(1, 0);
        assertThat(paced.searches()).isEqualTo(1);
    }
}
