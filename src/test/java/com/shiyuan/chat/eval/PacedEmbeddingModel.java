package com.shiyuan.chat.eval;

import java.time.Duration;
import java.time.Instant;
import java.util.function.Supplier;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

/**
 * Keeps the agent eval inside Voyage's free-tier rate limit (about 3 requests a minute without a payment method;
 * a burst answers HTTP 429, found on the first eval run 2026-12-07). It never waits inside a search, which would
 * eat the question's 35 s deadline: the runner asks {@link #waitBeforeNext()} between questions.
 */
final class PacedEmbeddingModel implements EmbeddingModel {

    private final EmbeddingModel inner;
    private final Duration gap;
    private final Supplier<Instant> clock;
    private Instant lastSearch;
    private int searches;

    PacedEmbeddingModel(EmbeddingModel inner, Duration gap, Supplier<Instant> clock) {
        this.inner = inner;
        this.gap = gap;
        this.clock = clock;
    }

    /** How long to wait so the next question's search starts at least {@code gap} after the last one. */
    synchronized Duration waitBeforeNext() {
        if (lastSearch == null) {
            return Duration.ZERO;
        }
        Duration left = gap.minus(Duration.between(lastSearch, clock.get()));
        return left.isNegative() ? Duration.ZERO : left;
    }

    synchronized int searches() {
        return searches;
    }

    @Override
    public float[] embed(String query) {
        synchronized (this) {
            lastSearch = clock.get();
            searches++;
        }
        return inner.embed(query);
    }

    @Override
    public float[] embed(Document document) {
        return inner.embed(document);
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        return inner.call(request);
    }

    @Override
    public int dimensions() {
        return inner.dimensions();
    }
}
