package com.medislot.appointment;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;
import com.medislot.appointment.client.AccountClient;
import com.medislot.appointment.dto.SchedulePublication;
import com.medislot.appointment.repository.AppointmentReceipts;
import com.medislot.appointment.service.AppointmentProposals;
import com.medislot.appointment.service.Appointments;
import com.medislot.appointment.service.SlotPublicationService;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;

// Verify HTTP health without connecting to a MySQL instance or applying migrations.
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration"
)
class AppointmentServiceApplicationTests {
    private static final String TOKEN = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(new SecureRandom().generateSeed(32));
    @MockitoBean private SlotPublicationService publications;
    @MockitoBean private Appointments appointments;
    @MockitoBean private AppointmentProposals proposals;
    @MockitoBean private AppointmentReceipts receipts;
    @MockitoBean private JwtDecoder jwtDecoder;
    @MockitoBean private AccountClient accounts;

    @DynamicPropertySource
    static void configuration(DynamicPropertyRegistry registry) {
        registry.add("DOCTOR_PUBLICATION_TOKEN", () -> TOKEN);
    }

    @LocalServerPort
    private int port;

    @Test
    void healthEndpointReportsUp() throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/actuator/health"))
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build();

        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            assertEquals("{\"status\":\"UP\"}", response.body());
        }
    }

    @Test
    void publicAppointmentsRequireJwtRoleAndCurrentAccount() throws Exception {
        URI uri = URI.create("http://localhost:" + port + "/api/v1/appointments");
        var request = HttpRequest.newBuilder(uri).header("Authorization", "Bearer " + TOKEN);
        when(jwtDecoder.decode(TOKEN)).thenThrow(new BadJwtException("Invalid token."));
        try (var client = HttpClient.newHttpClient()) {
            assertEquals(401, client.send(request.GET().build(), HttpResponse.BodyHandlers.discarding()).statusCode());

            var doctor = Jwt.withTokenValue(TOKEN).header("alg", "HS256").claim("role", "DOCTOR").build();
            org.mockito.Mockito.doReturn(doctor).when(jwtDecoder).decode(TOKEN);
            assertEquals(403, client.send(request.POST(HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode());

            var denied = org.mockito.Mockito.mock(feign.FeignException.Forbidden.class);
            when(denied.status()).thenReturn(403);
            when(accounts.activeAccount("Bearer " + TOKEN)).thenThrow(denied);
            assertEquals(403, client.send(request.GET().build(), HttpResponse.BodyHandlers.discarding()).statusCode());
        }
    }

    @Test
    void internalPublicationRequiresDedicatedServiceToken() throws Exception {
        UUID doctor = UUID.randomUUID();
        UUID command = UUID.randomUUID();
        String body = """
                {"commandId":"%s","scheduleId":"%s","revision":1,"startsAt":"2030-02-01T09:00:00Z",
                "endsAt":"2030-02-01T10:00:00Z","slotDurationMinutes":30,"active":true}
                """.formatted(command, UUID.randomUUID());
        when(publications.publish(eq(doctor.toString()), any()))
                .thenReturn(new SchedulePublication.Decision(command.toString(), 1, true));
        URI uri = URI.create("http://localhost:" + port + "/internal/v1/doctors/" + doctor + "/schedule-publications");
        try (var client = HttpClient.newHttpClient()) {
            var unauthorized = HttpRequest.newBuilder(uri).header("Content-Type", "application/json")
                    .PUT(HttpRequest.BodyPublishers.ofString(body)).build();
            assertEquals(401, client.send(unauthorized, HttpResponse.BodyHandlers.discarding()).statusCode());
            var wrong = HttpRequest.newBuilder(uri).header("Content-Type", "application/json")
                    .header("Authorization", "Bearer wrong-token")
                    .PUT(HttpRequest.BodyPublishers.ofString(body)).build();
            assertEquals(401, client.send(wrong, HttpResponse.BodyHandlers.discarding()).statusCode());
            var authorized = HttpRequest.newBuilder(uri).header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + TOKEN)
                    .PUT(HttpRequest.BodyPublishers.ofString(body)).build();
            assertEquals(200, client.send(authorized, HttpResponse.BodyHandlers.discarding()).statusCode());
        }
    }
}
