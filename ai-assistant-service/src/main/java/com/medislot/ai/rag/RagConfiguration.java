package com.medislot.ai.rag;

import java.time.Duration;
import java.io.IOException;
import org.springframework.ai.chat.client.ChatClient;

import com.google.genai.Client;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.QdrantGrpcClient;
import org.springframework.ai.google.genai.embedding.GoogleGenAiEmbeddingConnectionDetails;
import org.springframework.ai.google.genai.text.GoogleGenAiTextEmbeddingModel;
import org.springframework.ai.google.genai.text.GoogleGenAiTextEmbeddingOptions;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "medislot.rag.enabled", havingValue = "true")
@Lazy
class RagConfiguration {
    @Value("${medislot.rag.top-k:3}") private int topK = 3;
    @Value("${medislot.rag.threshold:0.4}") private double threshold = 0.4;

    @Bean
    KnowledgeAnswers knowledgeAnswers(KnowledgeRetrieval retrieval, ChatClient chat,
            @Value("${medislot.rag.chunk-chars:800}") int chunkChars) throws IOException {
        return new KnowledgeAnswers(retrieval, chat, KnowledgeCatalog.load(chunkChars));
    }

    @Bean(destroyMethod = "close")
    QdrantClient localQdrant() {
        return new QdrantClient(QdrantGrpcClient.newBuilder("127.0.0.1", 6334, false)
                .withTimeout(Duration.ofSeconds(2)).build());
    }

    @Bean
    KnowledgeRetrieval knowledgeRetrieval(Client client, QdrantClient qdrant,
            @Value("${medislot.rag.collection}") String collection) {
        return new KnowledgeRetrieval(qdrant, collection, embeddings(client), topK, threshold);
    }

    static KnowledgeEmbeddings embeddings(Client client) {
        var connection = GoogleGenAiEmbeddingConnectionDetails.builder().genAiClient(client).build();
        var options = GoogleGenAiTextEmbeddingOptions.builder().model(KnowledgeEmbeddings.MODEL)
                .dimensions(KnowledgeEmbeddings.DIMENSIONS).build();
        var provider = new GoogleGenAiTextEmbeddingModel(connection, options,
                new RetryTemplate(RetryPolicy.builder().maxRetries(0).build()));
        return new KnowledgeEmbeddings(provider);
    }
}
