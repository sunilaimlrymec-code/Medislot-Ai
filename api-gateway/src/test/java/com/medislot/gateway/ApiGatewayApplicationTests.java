package com.medislot.gateway;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.security.SecureRandom;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.crypto.spec.SecretKeySpec;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ApiGatewayApplicationTests {
    private static final byte[] KEY = new SecureRandom().generateSeed(32);
    private static final AtomicBoolean REJECT_PATIENT_SESSION = new AtomicBoolean();
    private static final HttpServer UPSTREAM = startStub();

    @LocalServerPort
    private int port;

    @DynamicPropertySource
    static void configuration(DynamicPropertyRegistry registry) {
        registry.add("JWT_SIGNING_KEY", () -> Base64.getEncoder().encodeToString(KEY));
        registry.add("PATIENT_SERVICE_URL", () -> "http://127.0.0.1:" + UPSTREAM.getAddress().getPort());
        registry.add("DOCTOR_SERVICE_URL", () -> "http://127.0.0.1:" + UPSTREAM.getAddress().getPort());
        registry.add("APPOINTMENT_SERVICE_URL", () -> "http://127.0.0.1:" + UPSTREAM.getAddress().getPort());
    }

    @AfterAll
    static void stopStub() {
        UPSTREAM.stop(0);
    }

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
    void protectedRouteRejectsInvalidTokenAndForwardsValidToken() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            var invalid = client.send(profileRequest("invalid-token"), HttpResponse.BodyHandlers.ofString());
            assertEquals(401, invalid.statusCode());
            var valid = client.send(profileRequest(signToken()), HttpResponse.BodyHandlers.ofString());
            assertEquals(204, valid.statusCode());
        }
    }

    @Test
    void patientManagementRoutesRequireAdminAndPatientSessionsAreChecked() throws Exception {
        String directory = "/api/v1/admin/patients";
        String patient = signToken("PATIENT");
        String doctor = signToken("DOCTOR");
        String admin = signToken("ADMIN");
        try (var client = HttpClient.newHttpClient()) {
            assertEquals(401, client.send(doctorRequest(directory, null), HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(403, client.send(doctorRequest(directory, patient), HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(403, client.send(doctorRequest(directory, doctor), HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(204, client.send(doctorRequest(directory, admin), HttpResponse.BodyHandlers.discarding()).statusCode());

            var status = directory + "/a4e13022-1dd5-49e3-b766-c97cf2919ac2/status";
            for (String bearer : List.of(patient, doctor, admin)) {
                var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + status))
                        .header("Authorization", "Bearer " + bearer)
                        .method("PATCH", HttpRequest.BodyPublishers.noBody()).build();
                assertEquals(bearer.equals(admin) ? 204 : 403,
                        client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
            }
            REJECT_PATIENT_SESSION.set(true);
            try {
                assertEquals(401, client.send(doctorRequest("/api/v1/doctors", patient),
                        HttpResponse.BodyHandlers.discarding()).statusCode());
            } finally {
                REJECT_PATIENT_SESSION.set(false);
            }
        }
    }

    @Test
    void routesDoctorDirectoryForPatientsAndDoctorManagementOnlyForDoctors() throws Exception {
        String directory = "/api/v1/doctors";
        String schedule = directory + "/" + UUID.randomUUID() + "/schedule";
        try (var client = HttpClient.newHttpClient()) {
            assertEquals(401, client.send(doctorRequest(directory, null), HttpResponse.BodyHandlers.discarding()).statusCode());
            String patient = signToken("PATIENT");
            assertEquals(204, client.send(doctorRequest(directory, patient), HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(403, client.send(doctorRequest(schedule, patient), HttpResponse.BodyHandlers.discarding()).statusCode());
            String doctor = signToken("DOCTOR");
            assertEquals(204, client.send(doctorRequest(schedule, doctor), HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(204, client.send(doctorRequest("/api/v1/slots", patient),
                    HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(204, client.send(doctorRequest("/api/v1/appointments", doctor),
                    HttpResponse.BodyHandlers.discarding()).statusCode());
            var book = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/appointments"))
                    .header("Authorization", "Bearer " + doctor).POST(HttpRequest.BodyPublishers.noBody()).build();
            assertEquals(403, client.send(book, HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(403, client.send(doctorRequest("/internal/v1/accounts/doctor", doctor),
                    HttpResponse.BodyHandlers.discarding()).statusCode());
        }
    }

    private HttpRequest doctorRequest(String path, String token) {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(Duration.ofSeconds(10));
        if (token != null) { request.header("Authorization", "Bearer " + token); }
        return request.GET().build();
    }

    private HttpRequest profileRequest(String token) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/patients/me"))
                .header("Authorization", "Bearer " + token).timeout(Duration.ofSeconds(10)).GET().build();
    }

    private String signToken() {
        return signToken("PATIENT");
    }

    private String signToken(String role) {
        var encoder = NimbusJwtEncoder.withSecretKey(new SecretKeySpec(KEY, "HmacSHA256"))
                .algorithm(MacAlgorithm.HS256).build();
        var claims = JwtClaimsSet.builder().issuer("https://medislot.local/patient-service")
                .subject(UUID.randomUUID().toString()).audience(List.of("medislot-api"))
                .claim("role", role).expiresAt(Instant.now().plusSeconds(120)).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }

    private static HttpServer startStub() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/v1/patients/me", exchange -> {
                exchange.sendResponseHeaders(exchange.getRequestHeaders().containsKey("Authorization") ? 204 : 400, -1);
                exchange.close();
            });
            server.createContext("/api/v1/doctors", exchange -> {
                exchange.sendResponseHeaders(exchange.getRequestHeaders().containsKey("Authorization") ? 204 : 400, -1);
                exchange.close();
            });
            server.createContext("/internal/v1/accounts/me", exchange -> {
                try (exchange) {
                    boolean valid = exchange.getRequestHeaders().containsKey("Authorization")
                            && !REJECT_PATIENT_SESSION.get();
                    exchange.sendResponseHeaders(valid ? 200 : 401, -1);
                }
            });
            for (String path : List.of("/api/v1/slots", "/api/v1/appointments", "/api/v1/admin/patients")) {
                server.createContext(path, exchange -> {
                    exchange.sendResponseHeaders(exchange.getRequestHeaders().containsKey("Authorization") ? 204 : 400, -1);
                    exchange.close();
                });
            }
            server.start();
            return server;
        } catch (IOException exception) {
            throw new IllegalStateException("Could not start local gateway test upstream", exception);
        }
    }
}
