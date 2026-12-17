package com.medislot.ai.rag;

import java.util.List;

import com.google.common.util.concurrent.Futures;
import com.google.genai.Client;
import com.google.genai.Models;
import com.google.genai.types.EmbedContentConfig;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.grpc.Collections.*;
import io.qdrant.client.grpc.Points.SearchPoints;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class KnowledgeRetrievalTests {
    private static final String COLLECTION = "medislot_knowledge_base";
    private final QdrantClient client = mock(QdrantClient.class);
    private final EmbeddingModel model = mock(EmbeddingModel.class);
    private final KnowledgeRetrieval retrieval = new KnowledgeRetrieval(client, COLLECTION, new KnowledgeEmbeddings(model));

    @Test
    void disabledByDefaultAndLazyWhenEnabled() {
        var context = new ApplicationContextRunner().withUserConfiguration(RagConfiguration.class);
        context.run(app -> assertFalse(app.containsBean("knowledgeRetrieval")));
        context.withPropertyValues("medislot.rag.enabled=true", "medislot.rag.collection=" + COLLECTION)
                .run(app -> {
                    assertTrue(app.containsBean("knowledgeRetrieval"));
                    assertFalse(app.getBeanFactory().containsSingleton("localQdrant"));
                });
    }

    @Test
    void springAiProviderConstructionDoesNotProbeGemini() {
        var gemini = mock(Client.class);
        assertNotNull(new RagConfiguration().knowledgeRetrieval(gemini, client, COLLECTION));
        verifyNoInteractions(gemini, client);
    }

    @Test
    void configuresGeminiFor768DimensionsWithoutContactingGoogle() {
        var gemini = mock(Client.class);
        var models = mock(Models.class);
        ReflectionTestUtils.setField(gemini, "models", models);
        when(client.getCollectionInfoAsync(COLLECTION)).thenReturn(Futures.immediateFuture(schema(768).build()));
        when(models.embedContent(anyString(), anyList(), any(EmbedContentConfig.class)))
                .thenThrow(new IllegalStateException());
        var configured = new RagConfiguration().knowledgeRetrieval(gemini, client, COLLECTION);
        assertTrue(configured.search("Find Doctors").isEmpty());
        verify(models).embedContent(eq("gemini-embedding-2"), eq(List.of("task: search result | query: Find Doctors")),
                argThat(config -> config.outputDimensionality().orElseThrow() == 768));
        verifyNoMoreInteractions(models);
    }

    @Test
    void googleAdapterAcceptsTheReviewedDocumentAndReturnsTheConfiguredWidth() throws Exception {
        var gemini = mock(Client.class);
        var models = mock(Models.class);
        ReflectionTestUtils.setField(gemini, "models", models);
        var vector = com.google.genai.types.ContentEmbedding.builder()
                .values(java.util.Collections.nCopies(768, 0f)).build();
        when(models.embedContent(anyString(), anyList(), any(EmbedContentConfig.class)))
                .thenReturn(com.google.genai.types.EmbedContentResponse.builder().embeddings(vector).build());
        var guide = KnowledgeCatalog.load(800).getFirst();
        assertEquals(768, RagConfiguration.embeddings(gemini).embedGuide(guide).length);
        verify(models).embedContent(eq("gemini-embedding-2"), anyList(),
                argThat(options -> options.outputDimensionality().orElseThrow() == 768));
    }

    @Test
    void unavailableIncompatibleAndEmptyCollectionsSkipEmbedding() {
        when(client.getCollectionInfoAsync(COLLECTION))
                .thenReturn(Futures.immediateFailedFuture(new IllegalStateException()))
                .thenReturn(Futures.immediateFuture(schema(3072).build()))
                .thenReturn(Futures.immediateFuture(schema(768).setPointsCount(0).build()));
        assertTrue(retrieval.search("Find Doctors").isEmpty());
        assertTrue(retrieval.search("Find Doctors").isEmpty());
        assertTrue(retrieval.search("Find Doctors").orElseThrow().isEmpty());
        verifyNoInteractions(model);
    }

    @Test
    void realVectorStoreSendsOnlyTheMockedQueryVector() {
        when(client.getCollectionInfoAsync(COLLECTION)).thenReturn(Futures.immediateFuture(schema(768).build()));
        when(model.call(any(EmbeddingRequest.class))).thenReturn(
                new EmbeddingResponse(List.of(new Embedding(new float[768], 0))));
        when(client.searchAsync(any(SearchPoints.class))).thenReturn(Futures.immediateFuture(List.of()));
        assertTrue(retrieval.search("Find Doctors").orElseThrow().isEmpty());
        verify(client).searchAsync(argThat((SearchPoints request) -> request.getVectorCount() == 768
                && request.getCollectionName().equals(COLLECTION) && request.getLimit() == 3));
        verify(client).getCollectionInfoAsync(COLLECTION);
        verifyNoMoreInteractions(client);
    }

    private static CollectionInfo.Builder schema(int size) {
        var vector = VectorParams.newBuilder().setSize(size).setDistance(Distance.Cosine);
        var params = CollectionParams.newBuilder().setVectorsConfig(VectorsConfig.newBuilder().setParams(vector));
        return CollectionInfo.newBuilder().setConfig(CollectionConfig.newBuilder().setParams(params));
    }
}
