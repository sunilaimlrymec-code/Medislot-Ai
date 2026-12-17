package com.medislot.ai.rag;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

import org.springframework.core.io.ClassPathResource;

/** The reviewed filenames and exact contents are the only allowed ingestion inputs. */
final class KnowledgeCatalog {
    static final String COLLECTION = "medislot_knowledge_base";
    private static final Map<String, String> REVIEWED = Map.of(
            "application-guide.md", "3fb85170b0cb6d15f19f77077757cf1fd7ec7c7dc16f6f3d2f1e9bb2d69b97e2",
            "appointment-guide.md", "8b22277d5fa98b6d09aba120a841c84892a8219b749206c6d76991c6f61033b6",
            "billing-guide.md", "1bb095933db5fc222e819cc66cd10bb0af760a5c8a46812962aa48ee5f78adb6",
            "cancellation-rescheduling.md", "e0e3caaaa26c64f6193766b7ddf78c37670a2549fa8ac08684922c632c2fc2d4",
            "doctor-specializations.md", "dd6b47b66c9212a4d300a1670a5aaa9a53692ccd7d2176d1341ade6c60c120f6",
            "patient-faq.md", "4b8d2c3e65695d8757b731d161342abe747b64b68a9fcae7e7741187389e87d6",
            "privacy-security.md", "8e7dde2497907f9164364078f8cdee2d13804fb446665ca940376df740317406");

    record Chunk(String source, int number, String text) {
        boolean reviewed() {
            return number == 1 && hash(text + "\n").equals(REVIEWED.get(source));
        }

        UUID id() {
            if (number != 1 || !REVIEWED.containsKey(source)) {
                throw new IllegalStateException("Additional chunk IDs require review.");
            }
            return UUID.nameUUIDFromBytes((COLLECTION + "/" + source + "#" + number).getBytes(StandardCharsets.UTF_8));
        }

        String fingerprint() {
            return hash(KnowledgeEmbeddings.MODEL + "/" + KnowledgeEmbeddings.DIMENSIONS + "/" + text);
        }
    }

    static List<Chunk> load(int maxChars) throws IOException {
        if (maxChars < 256 || maxChars > 2000) { throw new IllegalArgumentException("Invalid chunk size."); }
        var chunks = new ArrayList<Chunk>();
        for (String name : new TreeSet<>(REVIEWED.keySet())) {
            String markdown = new ClassPathResource("knowledge/" + name)
                    .getContentAsString(StandardCharsets.UTF_8).replace("\r\n", "\n");
            if (!hash(markdown).equals(REVIEWED.get(name))) {
                throw new IllegalStateException("Guide changed. Review required before embedding: " + name);
            }
            var pieces = split(markdown, maxChars);
            for (int index = 0; index < pieces.size(); index++) {
                chunks.add(new Chunk(name, index + 1, pieces.get(index)));
            }
        }
        return List.copyOf(chunks);
    }

    static List<String> split(String markdown, int maxChars) {
        var pieces = new ArrayList<String>();
        String remaining = markdown.strip();
        while (remaining.length() > maxChars) {
            int end = remaining.lastIndexOf("\n\n", maxChars);
            if (end < maxChars / 3) { end = remaining.lastIndexOf(' ', maxChars); }
            if (end <= 0) { end = maxChars; }
            pieces.add(remaining.substring(0, end).strip());
            remaining = remaining.substring(end).stripLeading();
        }
        if (!remaining.isEmpty()) { pieces.add(remaining); }
        return pieces;
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
