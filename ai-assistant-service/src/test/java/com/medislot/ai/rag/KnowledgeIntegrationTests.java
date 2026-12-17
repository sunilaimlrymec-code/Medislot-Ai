package com.medislot.ai.rag;

import java.util.ArrayList;
import java.util.List;

import com.google.common.util.concurrent.Futures;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.grpc.Collections.*;
import io.qdrant.client.grpc.Points.*;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.embedding.*;

import static com.medislot.ai.rag.KnowledgeCatalog.COLLECTION;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class KnowledgeIntegrationTests {
    @Test
    void indexesOnceAndAnswersFromVerifiedResultsOnly() throws Exception {
        var client = mock(QdrantClient.class);
        var points = new ArrayList<RetrievedPoint>();
        var vector = VectorParams.newBuilder().setSize(768).setDistance(Distance.Cosine);
        var params = CollectionParams.newBuilder().setVectorsConfig(VectorsConfig.newBuilder().setParams(vector));
        var info = CollectionInfo.newBuilder().setConfig(CollectionConfig.newBuilder().setParams(params)).build();
        when(client.getCollectionInfoAsync(COLLECTION)).thenReturn(Futures.immediateFuture(info));
        when(client.retrieveAsync(eq(COLLECTION), anyList(), eq(true), eq(false), isNull()))
                .thenAnswer(call -> Futures.immediateFuture(List.copyOf(points)));
        when(client.upsertAsync(eq(COLLECTION), anyList())).thenAnswer(call -> {
            List<PointStruct> incoming = call.getArgument(1);
            for (var point : incoming) {
                points.add(RetrievedPoint.newBuilder().setId(point.getId()).putAllPayload(point.getPayloadMap()).build());
            }
            return Futures.immediateFuture(UpdateResult.getDefaultInstance());
        });
        var provider = mock(EmbeddingModel.class);
        when(provider.call(any(EmbeddingRequest.class))).thenReturn(
                new EmbeddingResponse(List.of(new Embedding(new float[768], 0))));
        var embeddings = new KnowledgeEmbeddings(provider);
        var importer = new KnowledgeIngestion(client, 800);
        assertEquals(7, importer.ingest(embeddings));
        assertEquals(0, importer.ingest(embeddings));
        assertEquals(7, points.stream().map(RetrievedPoint::getId).distinct().count());
        verify(provider, times(7)).call(any(EmbeddingRequest.class));
        var guides = KnowledgeCatalog.load(800);
        var bill = points.stream().filter(p -> p.getPayloadMap().get("source").getStringValue().equals("billing-guide.md"))
                .findFirst().orElseThrow();
        var result = ScoredPoint.newBuilder().setId(bill.getId()).setScore(1).putAllPayload(bill.getPayloadMap()).build();
        var tampered = result.toBuilder().putPayload("content", bill.getPayloadMap().get("source")).build();
        when(client.searchAsync(any(SearchPoints.class)))
                .thenReturn(Futures.immediateFuture(List.of(result)))
                .thenReturn(Futures.immediateFuture(List.of(result)))
                .thenReturn(Futures.immediateFuture(List.of(tampered)));
        var model = mock(ChatModel.class);
        when(model.getOptions()).thenReturn(org.springframework.ai.google.genai.GoogleGenAiChatOptions.builder()
                .model("gemini-3.1-flash-lite").build());
        when(model.call(any(Prompt.class))).thenReturn(reply("2"), reply("Show my bills."));
        var answers = new KnowledgeAnswers(new KnowledgeRetrieval(client, COLLECTION, embeddings),
                ChatClient.builder(model).build(), guides);
        var answer = answers.answer(null, GuideQuestion.PAY);
        assertEquals(List.of("billing-guide.md"), answer.sources(), answer.message());
        assertTrue(answer.message().contains("simulated payment"));
        assertNull(answers.answer(null, GuideQuestion.PAY).sources());
        assertNull(answers.answer(null, GuideQuestion.PAY).sources());
        verify(model, times(2)).call(any(Prompt.class));
        when(client.searchAsync(any(SearchPoints.class))).thenThrow(new IllegalStateException());
        assertNull(answers.answer(null, GuideQuestion.PAY).sources());
        verify(model, times(2)).call(any(Prompt.class));
    }

    private static ChatResponse reply(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    @Test
    void limitsChunksAndRoutesGeneralHelpSeparatelyFromLiveRequests() throws Exception {
        assertEquals(7, KnowledgeCatalog.load(800).size());
        assertTrue(KnowledgeCatalog.load(256).stream().allMatch(c -> c.text().length() <= 256));
        assertThrows(IllegalStateException.class, () -> new KnowledgeIngestion(mock(QdrantClient.class), 256));
        assertEquals(GuideQuestion.BOOK, GuideQuestion.match("how do i book an appointment"));
        assertEquals(GuideQuestion.MOVE, GuideQuestion.match("how can i reschedule"));
        assertEquals(GuideQuestion.PAY, GuideQuestion.match("how do i pay my bill"));
        assertEquals(GuideQuestion.UNKNOWN, GuideQuestion.match("what is the refund policy"));
        for (String live : List.of("show my bills", "how much should i pay", "show my appointments",
                "find doctors", "book an appointment", "cancel appointment", "when was my bill generated")) {
            assertNull(GuideQuestion.match(live));
        }
    }
}
