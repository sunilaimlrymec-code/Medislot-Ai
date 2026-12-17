package com.medislot.ai.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;

import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class Conversations {
    static final int MAX_RESULTS = 20;
    private static final int MAX_CONVERSATIONS = 128;
    private static final Duration IDLE_TTL = Duration.ofMinutes(15);
    private final LinkedHashMap<UUID, Session> sessions = new LinkedHashMap<>(16, 0.75f, true);
    private final Clock clock;
    private final int capacity;
    private final Duration ttl;

    public Conversations() { this(Clock.systemUTC(), MAX_CONVERSATIONS, IDLE_TTL); }

    Conversations(Clock clock, int capacity, Duration ttl) {
        this.clock = clock;
        this.capacity = capacity;
        this.ttl = ttl;
    }

    record Range(Instant from, Instant to) { }
    record Reference(UUID id, Instant start) { }
    record DoctorReference(UUID id, String name) { }

    static final class Session {
        final UUID id;
        private final String owner;
        private final ReentrantLock turn = new ReentrantLock();
        private Instant lastAccess;
        private int users;
        List<DoctorReference> doctors = List.of();
        List<Reference> slots = List.of();
        List<UUID> bills = List.of();
        List<UUID> appointments = List.of();
        List<String> healthHistory = List.of();
        UUID focusedDoctor;
        UUID focusedAppointment;
        Range range;
        boolean pendingProposal;

        void rememberHealthTurn(String question, String response) {
            var next = new java.util.ArrayList<>(healthHistory);
            next.add("Patient: " + question.strip());
            next.add("Assistant: " + response.strip());
            healthHistory = List.copyOf(next.subList(Math.max(0, next.size() - 4), next.size()));
        }

        private Session(UUID id, String owner, Instant now) {
            this.id = id;
            this.owner = owner;
            this.lastAccess = now;
        }
    }

    <T> T turn(String owner, UUID id, Function<Session, T> work) {
        var session = acquire(owner, id);
        boolean locked = false;
        try {
            locked = session.turn.tryLock(1, TimeUnit.SECONDS);
            if (!locked) {
                throw new AssistantFailure(HttpStatus.CONFLICT, "CONVERSATION_BUSY", "A conversation turn is already running.");
            }
            return work.apply(session);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssistantFailure(HttpStatus.SERVICE_UNAVAILABLE, "ASSISTANT_UNAVAILABLE", "The assistant is temporarily unavailable.");
        } finally {
            if (locked) { session.turn.unlock(); }
            synchronized (this) {
                session.users--;
                session.lastAccess = clock.instant();
            }
        }
    }

    private synchronized Session acquire(String owner, UUID id) {
        expire();
        Session session;
        if (id == null) {
            if (sessions.size() >= capacity) {
                var idle = sessions.values().stream().filter(candidate -> candidate.users == 0).findFirst();
                if (idle.isEmpty()) {
                    throw new AssistantFailure(HttpStatus.SERVICE_UNAVAILABLE, "ASSISTANT_BUSY", "Please try again shortly.");
                }
                sessions.remove(idle.get().id);
            }
            session = new Session(UUID.randomUUID(), owner, clock.instant());
            sessions.put(session.id, session);
        } else {
            session = sessions.get(id);
            if (session == null || !session.owner.equals(owner)) {
                throw new AssistantFailure(HttpStatus.NOT_FOUND, "CONVERSATION_NOT_FOUND", "The conversation was not found.");
            }
        }
        session.users++;
        return session;
    }

    @Scheduled(fixedDelay = 60_000)
    synchronized void expire() {
        var cutoff = clock.instant().minus(ttl);
        sessions.values().removeIf(session -> session.users == 0 && !session.lastAccess.isAfter(cutoff));
    }
}
