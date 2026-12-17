package com.medislot.ai.rag;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class KnowledgeEmbeddingsTests {
    private final EmbeddingModel provider = mock(EmbeddingModel.class);
    private final KnowledgeEmbeddings embeddings = new KnowledgeEmbeddings(provider);

    @Test
    void dimensionLookupAndRejectedInputsNeverCallGemini() {
        assertEquals(768, embeddings.dimensions());
        assertThrows(IllegalArgumentException.class, () -> embeddings.embed("Show my bills."));
        verifyNoInteractions(provider);
    }

    @Test
    void acceptsOnlyTheConfiguredVectorWidth() {
        when(provider.call(any(EmbeddingRequest.class))).thenReturn(
                new EmbeddingResponse(List.of(new Embedding(new float[768], 0))),
                new EmbeddingResponse(List.of(new Embedding(new float[3072], 0))));
        assertEquals(768, embeddings.embed("Find Doctors").length);
        assertThrows(IllegalStateException.class, () -> embeddings.embed("Find Doctors"));
    }
}
