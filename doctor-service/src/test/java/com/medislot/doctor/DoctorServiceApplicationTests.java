package com.medislot.doctor;

import java.net.URI;
import java.net.InetSocketAddress;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.security.SecureRandom;
import javax.crypto.spec.SecretKeySpec;

import com.medislot.doctor.service.DoctorProfiles;
import com.medislot.doctor.service.DoctorSchedules;
import com.medislot.doctor.dto.DoctorPage;
import com.medislot.doctor.dto.DoctorProfile;
import com.medislot.doctor.dto.Publication;
import com.medislot.doctor.client.AppointmentPublicationClient;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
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
class DoctorServiceApplicationTests {
    private static final byte[] KEY = new SecureRandom().generateSeed(32);
    private static final String DIRECTORY = "/api/v1/doctors";
    private static final String SERVICE_TOKEN = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(new SecureRandom().generateSeed(32));
    private static final Publication COMMAND = new Publication(UUID.randomUUID().toString(), UUID.randomUUID().toString(),
            1L, Instant.parse("2030-02-01T09:00:00Z"), Instant.parse("2030-02-01T10:00:00Z"), 30, true);
    private static final HttpServer UPSTREAM = startStub();
    @MockitoBean private DoctorProfiles profiles;
    @MockitoBean private DoctorSchedules schedules;
    @Autowired private AppointmentPublicationClient publicationClient;

    @DynamicPropertySource
    static void configuration(DynamicPropertyRegistry registry) {
        registry.add("JWT_SIGNING_KEY", () -> Base64.getEncoder().encodeToString(KEY));
        registry.add("DOCTOR_IDENTITY_TOKEN", () -> SERVICE_TOKEN);
        registry.add("PATIENT_SERVICE_URL", () -> "http://127.0.0.1:" + UPSTREAM.getAddress().getPort());
        registry.add("APPOINTMENT_SERVICE_URL", () -> "http://127.0.0.1:" + UPSTREAM.getAddress().getPort());
    }

    @AfterAll
    static void stopStub() { UPSTREAM.stop(0); }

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
    void rejectsMissingExpiredAndTamperedJwtDirectly() throws Exception {
        assertEquals(401, send(DIRECTORY, null).statusCode());
        assertEquals(401, send(DIRECTORY, token("DOCTOR", Instant.now().minusSeconds(10))).statusCode());
        String valid = token("DOCTOR", Instant.now().plusSeconds(60));
        int signatureStart = valid.lastIndexOf('.') + 1;
        String tampered = valid.substring(0, signatureStart) +
                (valid.charAt(signatureStart) == 'A' ? "B" : "A") + valid.substring(signatureStart + 1);
        assertEquals(401, send(DIRECTORY, tampered).statusCode());
    }

    @Test
    void patientCanSearchButCannotViewDoctorManagementSchedule() throws Exception {
        String patient = token("PATIENT", Instant.now().plusSeconds(60));
        when(profiles.search("Cardiology", 1, 5)).thenReturn(new DoctorPage(List.of(), 1, 5, 0));
        assertEquals(200, send(DIRECTORY + "?specialization=Cardiology&page=1&size=5", patient).statusCode());
        assertEquals(403, send(DIRECTORY + "/" + UUID.randomUUID() + "/schedule", patient).statusCode());
    }

    @Test
    void rejectsInvalidPaginationAndSpecialization() throws Exception {
        String patient = token("PATIENT", Instant.now().plusSeconds(60));
        assertEquals(400, send(DIRECTORY + "?page=-1", patient).statusCode());
        assertEquals(400, send(DIRECTORY + "?size=101", patient).statusCode());
        assertEquals(400, send(DIRECTORY + "?specialization=" + "x".repeat(101), patient).statusCode());
    }

    @Test
    void createsProfileUsingSignedSubjectAfterRealFeignIdentityCheck() throws Exception {
        String subject = UUID.randomUUID().toString();
        when(profiles.create(eq(subject), any())).thenReturn(new DoctorProfile(UUID.randomUUID().toString(),
                "Demo Doctor", "Cardiology", "MD", 5, "500.00", "INR", null));
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + DIRECTORY))
                .header("Authorization", "Bearer " + token("DOCTOR", Instant.now().plusSeconds(60), subject))
                .header("X-User-Id", UUID.randomUUID().toString())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"fullName":"Demo Doctor","specialization":"Cardiology","qualification":"MD",
                        "experienceYears":5,"consultationFee":500.00}
                        """)).build();
        try (var client = HttpClient.newHttpClient()) {
            assertEquals(201, client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
        }
    }

    @Test
    void sendsPublicationWithServiceBearerThroughRealFeign() {
        var decision = publicationClient.publish(UUID.randomUUID().toString(), COMMAND, "Bearer " + SERVICE_TOKEN);
        assertEquals(new Publication.Decision(COMMAND.commandId(), 1L, true), decision);
    }

    private HttpResponse<String> send(String path, String token) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(10));
        if (token != null) { builder.header("Authorization", "Bearer " + token); }
        // An untrusted role header cannot grant access.
        builder.header("X-Role", "DOCTOR");
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(builder.GET().build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    private String token(String role, Instant expiration) {
        return token(role, expiration, UUID.randomUUID().toString());
    }

    private String token(String role, Instant expiration, String subject) {
        var encoder = NimbusJwtEncoder.withSecretKey(new SecretKeySpec(KEY, "HmacSHA256"))
                .algorithm(MacAlgorithm.HS256).build();
        var claims = JwtClaimsSet.builder().issuer("https://medislot.local/patient-service")
                .audience(List.of("medislot-api")).subject(subject)
                .claim("role", role).expiresAt(expiration).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }

    private static HttpServer startStub() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/internal/v1/accounts/me", exchange -> {
                try (exchange) {
                    exchange.sendResponseHeaders(exchange.getRequestHeaders().containsKey("Authorization") ? 200 : 401, -1);
                }
            });
            server.createContext("/internal/v1/accounts/doctor", exchange -> {
                var headers = exchange.getRequestHeaders();
                boolean valid = SERVICE_TOKEN.equals(headers.getFirst("X-Doctor-Service-Token"))
                        && headers.getFirst("Authorization") != null
                        && headers.getFirst("Authorization").startsWith("Bearer ey");
                exchange.sendResponseHeaders(valid ? 204 : 403, -1);
                exchange.close();
            });
            server.createContext("/internal/v1/doctors/", exchange -> {
                String body = new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                boolean valid = ("Bearer " + SERVICE_TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))
                        && exchange.getRequestMethod().equals("PUT") && body.contains(COMMAND.commandId());
                byte[] reply = """
                        {"commandId":"%s","revision":1,"accepted":true}
                        """.formatted(COMMAND.commandId()).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(valid ? 200 : 403, reply.length);
                try (var response = exchange.getResponseBody()) { response.write(reply); }
            });
            server.start();
            return server;
        } catch (IOException error) {
            throw new IllegalStateException("Could not start the doctor test upstream", error);
        }
    }
}
