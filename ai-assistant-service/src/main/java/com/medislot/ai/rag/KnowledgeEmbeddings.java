package com.medislot.ai.rag;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

/** Only fixed public questions and verified guide chunks reach the embedding provider. */
final class KnowledgeEmbeddings implements EmbeddingModel {
    static final String MODEL = "gemini-embedding-2";
    static final int DIMENSIONS = 768;
    private static final Set<String> PUBLIC_QUERIES = Set.of(
            "Find Doctors", "Book Appointment", "My Appointments", "My Bills");
    private final EmbeddingModel delegate;

    KnowledgeEmbeddings(EmbeddingModel delegate) {
        this.delegate = delegate;
    }

    @Override
    public int dimensions() {
        // Spring AI's default implementation may probe the provider with a real request.
        return DIMENSIONS;
    }

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        var queries = request.getInstructions();
        if (queries.size() != 1 || (!PUBLIC_QUERIES.contains(queries.getFirst())
                && Arrays.stream(GuideQuestion.values()).noneMatch(topic ->
                        topic != GuideQuestion.UNKNOWN && topic.question.equals(queries.getFirst())))) {
            throw new IllegalArgumentException("Only a reviewed public query is allowed.");
        }
        return embedText("task: search result | query: " + queries.getFirst());
    }

    float[] embedGuide(KnowledgeCatalog.Chunk guide) {
        if (!guide.reviewed()) { throw new IllegalArgumentException("Unreviewed guide."); }
        return embedText("title: " + guide.text().lines().findFirst().orElseThrow().substring(2)
                + " | text: " + guide.text()).getResult().getOutput();
    }

    private EmbeddingResponse embedText(String text) {
        var response = delegate.call(new EmbeddingRequest(List.of(text), null));
        if (response.getResults().size() != 1 || response.getResult().getOutput().length != DIMENSIONS) {
            throw new IllegalStateException("Unexpected embedding dimensions.");
        }
        for (float value : response.getResult().getOutput()) {
            if (!Float.isFinite(value)) { throw new IllegalStateException("Invalid embedding value."); }
        }
        return response;
    }

    @Override
    public float[] embed(Document document) {
        throw new UnsupportedOperationException("Use the reviewed guide importer.");
    }
}
