package com.medislot.ai.rag;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import io.qdrant.client.QdrantClient;
import io.qdrant.client.grpc.Collections.Distance;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.qdrant.QdrantVectorStore;

/** Search only after validating the local collection. */
public final class KnowledgeRetrieval {
    private final QdrantClient client;
    private final String collection;
    private final QdrantVectorStore store;
    private final int topK;
    private final double threshold;

    KnowledgeRetrieval(QdrantClient client, String collection, KnowledgeEmbeddings embeddings) {
        this(client, collection, embeddings, 3, 0.4);
    }

    KnowledgeRetrieval(QdrantClient client, String collection, KnowledgeEmbeddings embeddings, int topK, double threshold) {
        if (topK < 1 || topK > 7 || !(threshold >= 0 && threshold <= 1)) {
            throw new IllegalArgumentException("Invalid retrieval settings.");
        }
        this.topK = topK;
        this.threshold = threshold;
        if (!collection.matches("[a-zA-Z0-9_-]{1,128}")) {
            throw new IllegalArgumentException("Invalid Qdrant collection name.");
        }
        this.client = client;
        this.collection = collection;
        this.store = QdrantVectorStore.builder(client, embeddings).collectionName(collection)
                .contentFieldName("content").dimensions(KnowledgeEmbeddings.DIMENSIONS).initializeSchema(false).build();
    }

    /** An absent result means unavailable. A present empty list means no matches. */
    public Optional<List<Document>> search(String publicQuery) {
        try {
            var info = client.getCollectionInfoAsync(collection).get(2, TimeUnit.SECONDS);
            var vectors = info.getConfig().getParams().getVectorsConfig().getParams();
            if (vectors.getSize() != KnowledgeEmbeddings.DIMENSIONS || vectors.getDistance() != Distance.Cosine) {
                return Optional.empty();
            }
            if (info.hasPointsCount() && info.getPointsCount() == 0) { return Optional.of(List.of()); }
            var request = SearchRequest.builder().query(publicQuery).topK(topK).similarityThreshold(threshold).build();
            return Optional.of(store.similaritySearch(request));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (ExecutionException | TimeoutException | RuntimeException unavailable) {
            return Optional.empty();
        }
    }
}
