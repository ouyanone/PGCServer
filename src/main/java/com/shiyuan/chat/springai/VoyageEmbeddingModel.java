package com.shiyuan.chat.springai;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * Voyage AI embeddings as a Spring AI {@link EmbeddingModel} (Spring AI 1.1.8 has no Voyage module): one POST
 * to /v1/embeddings with RestClient. Ported from PGCRagLab, where voyage-4 won the retrieval comparison.
 *
 * <p>Voyage embeds questions and documents slightly differently. Spring AI's vector stores call
 * {@link #embed(String)} for the question and {@link #embed(Document)} for a chunk, so those pick the
 * {@code input_type}. No retry: a member is waiting, inside the question's deadline.
 *
 * <p>Errors carry the HTTP status only: the response body can echo the input.
 */
public class VoyageEmbeddingModel implements EmbeddingModel {

    public static final String URL = "https://api.voyageai.com/v1";
    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    static final Duration READ_TIMEOUT = Duration.ofSeconds(10);

    record VoyageRequest(List<String> input, String model, String input_type) {}

    record VoyageData(float[] embedding, int index) {}

    record VoyageResponse(List<VoyageData> data) {}

    private final RestClient http;
    private final String model;

    public VoyageEmbeddingModel(String baseUrl, String apiKey, String model) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException("Voyage API key is not set (pgc.chat.rules.voyage-api-key).");
        }
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build());
        factory.setReadTimeout(READ_TIMEOUT);
        this.http = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .defaultHeader("Authorization", "Bearer " + apiKey)
                .build();
        this.model = model;
    }

    /** The question side of a search. */
    @Override
    public float[] embed(String query) {
        return embed(List.of(query), "query").get(0);
    }

    /** The chunk side, when a vector store adds a document. */
    @Override
    public float[] embed(Document document) {
        return embed(List.of(document.getText()), "document").get(0);
    }

    /** Spring AI's batch entry point: treated as documents. */
    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        List<float[]> vectors = embed(request.getInstructions(), "document");
        List<Embedding> results = new ArrayList<>();
        for (int i = 0; i < vectors.size(); i++) {
            results.add(new Embedding(vectors.get(i), i));
        }
        return new EmbeddingResponse(results);
    }

    /** voyage-4's default size; saves the test call Spring AI would otherwise make to find out. */
    @Override
    public int dimensions() {
        return 1024;
    }

    private List<float[]> embed(List<String> texts, String inputType) {
        VoyageResponse response;
        try {
            response = http.post().uri("/embeddings")
                    .body(new VoyageRequest(texts, model, inputType))
                    .retrieve()
                    .body(VoyageResponse.class);
        } catch (RestClientResponseException e) {
            throw new IllegalStateException("Voyage embeddings: HTTP " + e.getStatusCode().value());
        }
        if (response == null || response.data() == null || response.data().size() != texts.size()) {
            throw new IllegalStateException("Voyage embeddings: unexpected reply");
        }
        float[][] ordered = new float[texts.size()][];
        response.data().forEach(d -> ordered[d.index()] = d.embedding());
        return List.of(ordered);
    }
}
