package com.medislot.ai.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ConversationsTests {
    private static final String OWNER = "098e27f4-793f-4620-9de4-a525f0e118d7";
    private static final String OTHER = "b1b788fa-7597-4bb0-a957-42ecc9ab98f7";

    @Test
    void expiresIdleConversationsAndEvictsOldestAtCapacity() {
        var now = new AtomicReference<>(Instant.EPOCH);
        var clock = mock(Clock.class);
        when(clock.instant()).thenAnswer(call -> now.get());
        var memory = new Conversations(clock, 2, Duration.ofMinutes(15));
        var first = memory.turn(OWNER, null, session -> session.id);
        var second = memory.turn(OWNER, null, session -> session.id);
        var third = memory.turn(OTHER, null, session -> session.id);

        assertNotEquals(first, third);
        assertEquals("CONVERSATION_NOT_FOUND", assertThrows(AssistantFailure.class,
                () -> memory.turn(OWNER, first, session -> session.id)).code());
        assertEquals(second, memory.turn(OWNER, second, session -> session.id));
        now.set(Instant.EPOCH.plus(Duration.ofMinutes(15)));
        memory.expire();
        assertEquals("CONVERSATION_NOT_FOUND", assertThrows(AssistantFailure.class,
                () -> memory.turn(OWNER, second, session -> session.id)).code());
    }

    @Test
    void concurrentTurnsCannotEnterTheSameConversationTogether() throws Exception {
        var memory = new Conversations();
        var id = memory.turn(OWNER, null, session -> session.id);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            try {
                var first = executor.submit(() -> memory.turn(OWNER, id, session -> {
                    started.countDown();
                    try { assertTrue(release.await(5, SECONDS)); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); fail(e); }
                    return session.id;
                }));
                assertTrue(started.await(5, SECONDS));
                assertEquals("CONVERSATION_BUSY", assertThrows(AssistantFailure.class,
                        () -> memory.turn(OWNER, id, session -> fail("Second turn entered"))).code());
                release.countDown();
                assertEquals(id, first.get(5, SECONDS));
            } finally { release.countDown(); }
        }
    }
}
