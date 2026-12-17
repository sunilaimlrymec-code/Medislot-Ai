package com.medislot.ai.rag;

import java.io.Console;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.*;

import com.medislot.ai.config.AssistantModel;
import io.qdrant.client.PointIdFactory;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.grpc.Collections.Distance;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.EmbeddedDocument;
import org.springframework.ai.vectorstore.qdrant.QdrantVectorStore;

import static com.medislot.ai.rag.KnowledgeCatalog.COLLECTION;

/** Explicit local command, deliberately outside Spring startup, HTTP and MCP. */
public final class KnowledgeIngestion {
    private final QdrantClient client;
    private final List<KnowledgeCatalog.Chunk> guides;

    KnowledgeIngestion(QdrantClient client, int chunkChars) throws Exception {
        this.client = client;
        guides = KnowledgeCatalog.load(chunkChars);
        if (guides.size() != 7 || guides.stream().anyMatch(chunk -> chunk.number() != 1)) {
            throw new IllegalStateException("Chunk layout requires separate approval.");
        }
    }

    List<KnowledgeCatalog.Chunk> missing() throws Exception {
        var info = client.getCollectionInfoAsync(COLLECTION).get();
        var params = info.getConfig().getParams().getVectorsConfig().getParams();
        if (params.getSize() != KnowledgeEmbeddings.DIMENSIONS || params.getDistance() != Distance.Cosine) {
            throw new IllegalStateException("Incompatible collection.");
        }
        var expected = new LinkedHashMap<String, KnowledgeCatalog.Chunk>();
        for (var guide : guides) { expected.put(guide.id().toString(), guide); }
        var ids = guides.stream().map(chunk -> PointIdFactory.id(chunk.id())).toList();
        var points = client.retrieveAsync(COLLECTION, ids, true, false, null).get();
        for (var point : points) {
            var guide = expected.remove(point.getId().getUuid());
            var data = point.getPayloadMap();
            if (guide == null || !guide.source().equals(data.get("source").getStringValue())
                    || !guide.fingerprint().equals(data.get("fingerprint").getStringValue())
                    || !guide.text().equals(data.get("content").getStringValue())) {
                throw new IllegalStateException("Existing point differs from reviewed content.");
            }
        }
        return List.copyOf(expected.values());
    }

    int ingest(KnowledgeEmbeddings embeddings) throws Exception {
        var pending = missing();
        var store = QdrantVectorStore.builder(client, embeddings).collectionName(COLLECTION)
                .contentFieldName("content").dimensions(KnowledgeEmbeddings.DIMENSIONS).initializeSchema(false).build();
        for (var guide : pending) {
            var document = Document.builder().id(guide.id().toString()).text(guide.text())
                    .metadata(Map.of("source", guide.source(), "fingerprint", guide.fingerprint(), "chunk", guide.number()))
                    .build();
            store.upsert(List.of(new EmbeddedDocument(document, embeddings.embedGuide(guide))));
        }
        if (!missing().isEmpty()) { throw new IllegalStateException("Incomplete ingestion."); }
        return pending.size();
    }

    public static void main(String[] args) {
        int stage = 10;
        try (var file = FileChannel.open(Path.of(System.getProperty("java.io.tmpdir"), "medislot-knowledge.lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                var lock = file.tryLock();
                var qdrant = new RagConfiguration().localQdrant()) {
            if (lock == null) { throw new IllegalStateException("Ingestion already running."); }
            var importer = new KnowledgeIngestion(qdrant, Integer.parseInt(System.getenv().getOrDefault("RAG_CHUNK_CHARS", "800")));
            int count = importer.missing().size();
            System.out.println("Verified local collection. Reviewed chunks missing: " + count);
            if (count == 0 || Arrays.equals(args, new String[]{"--check"})) { return; }
            if (!Arrays.equals(args, new String[]{"--ingest"})) { throw new IllegalArgumentException(); }
            stage = 20;
            Console console = System.console();
            if (console == null) { throw new IllegalStateException("A local console is required."); }
            char[] secret = console.readPassword("Existing Gemini API key (hidden): ");
            if (secret == null || secret.length == 0) { throw new IllegalStateException(); }
            stage = 30;
            try (var gemini = new AssistantModel().assistantGeminiClient(new String(secret).strip())) {
                Arrays.fill(secret, '\0');
                stage = 40;
                int added = importer.ingest(RagConfiguration.embeddings(gemini));
                System.out.println("Verified all seven guides. Newly embedded: " + added);
            } finally {
                Arrays.fill(secret, '\0');
            }
        } catch (Exception error) {
            // Never print provider messages, URLs, request bodies or key material.
            for (Throwable cause = error; cause != null; cause = cause.getCause()) {
                if (cause instanceof com.google.genai.errors.ApiException api) {
                    System.err.println("Gemini rejected the embedding request. HTTP " + api.code());
                    System.exit(api.code());
                }
            }
            System.err.println("Ingestion stopped at stage " + stage + " (" + error.getClass().getSimpleName() + ").");
            System.exit(stage);
        }
    }
}
