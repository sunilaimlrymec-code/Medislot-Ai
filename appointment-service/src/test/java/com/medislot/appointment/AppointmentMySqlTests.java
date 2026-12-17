package com.medislot.appointment;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named = "APPOINTMENT_MYSQL_TESTS", matches = "true")
class AppointmentMySqlTests {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void concurrentBookingReplayFailedMoveAndCancellation() throws Exception {
        String base = input("BASE_URL").replaceFirst("/+$", "") + "/api/v1/appointments";
        String firstPatient = input("PATIENT_A_TOKEN");
        String secondPatient = input("PATIENT_B_TOKEN");
        String original = input("ORIGINAL_SLOT");
        String target = input("TARGET_SLOT");
        String firstKey = input("BOOK_A_KEY");
        String secondKey = input("BOOK_B_KEY");
        String targetKey = input("TARGET_BOOK_KEY");
        String moveKey = input("MOVE_KEY");

        try (var client = HttpClient.newHttpClient()) {
            var a = send(client, base, firstPatient, firstKey, original);
            var duplicate = send(client, base, firstPatient, firstKey, original);
            var b = send(client, base, secondPatient, secondKey, original);
            CompletableFuture.allOf(a, duplicate, b).join();
            boolean firstWon = a.join().statusCode() == 201;
            var winner = firstWon ? a.join() : b.join();
            var loser = firstWon ? b.join() : a.join();
            assertEquals(201, winner.statusCode());
            assertEquals(409, loser.statusCode());
            assertEquals(a.join().statusCode(), duplicate.join().statusCode());
            if (firstWon) {
                assertEquals(body(a.join()), body(duplicate.join()));
            }
            String owner = firstWon ? firstPatient : secondPatient;
            String other = firstWon ? secondPatient : firstPatient;
            String winningKey = firstWon ? firstKey : secondKey;
            String losingKey = firstWon ? secondKey : firstKey;
            var booked = body(winner);
            String id = booked.path("id").asText();
            expect(send(client, base + "/" + id + "/complete", owner, null, null), 403);

            assertEquals(booked, expect(send(client, base, owner, winningKey, original), 201));
            expect(send(client, base, owner, winningKey, target), 409);
            expect(send(client, base + "/" + id + "/cancel", other, null, null), 404);
            var blocker = expect(send(client, base, other, targetKey, target), 201);
            String blockerId = blocker.path("id").asText();
            String appointment = base + "/" + id;
            expect(send(client, appointment + "/reschedule", owner, moveKey, target), 409);
            expect(send(client, base, other, losingKey, original), 409);
            expect(send(client, base + "/" + blockerId + "/cancel", other, null, null), 200);

            var moved = expect(send(client, appointment + "/reschedule", owner, moveKey, target), 200);
            assertEquals(id, moved.path("id").asText());
            assertEquals(target, moved.path("slotId").asText());
            assertEquals(booked.path("consultationFee"), moved.path("consultationFee"));
            assertEquals(booked.path("currency"), moved.path("currency"));
            assertEquals("CANCELLED", expect(send(client, appointment + "/cancel", owner, null, null), 200)
                    .path("status").asText());
            assertEquals(moved, expect(send(client, appointment + "/reschedule", owner, moveKey, target), 200));
            assertEquals(booked, expect(send(client, base, owner, winningKey, original), 201));

            var rebooked = expect(send(client, base, other, losingKey, original), 201);
            assertNotEquals(id, rebooked.path("id").asText());
            expect(send(client, base + "/" + rebooked.path("id").asText() + "/cancel", other, null, null), 200);
        }
    }

    private static CompletableFuture<HttpResponse<String>> send(HttpClient client, String url, String bearer,
                                                                 String key, String slot) {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15))
                .header("Authorization", "Bearer " + bearer);
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        if (slot == null) {
            request.POST(HttpRequest.BodyPublishers.noBody());
        } else {
            request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(
                    JSON.createObjectNode().put("slotId", slot).toString()));
        }
        return client.sendAsync(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static JsonNode expect(CompletableFuture<HttpResponse<String>> future, int status) {
        var response = future.join();
        assertEquals(status, response.statusCode());
        return body(response);
    }

    private static JsonNode body(HttpResponse<String> response) {
        return JSON.readTree(response.body());
    }

    private static String input(String name) {
        String value = System.getenv("APPOINTMENT_MYSQL_TEST_" + name);
        assertTrue(value != null && !value.isBlank(), "Missing APPOINTMENT_MYSQL_TEST_" + name);
        return value;
    }
}
