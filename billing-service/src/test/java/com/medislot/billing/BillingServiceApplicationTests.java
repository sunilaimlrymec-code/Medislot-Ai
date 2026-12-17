package com.medislot.billing;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import com.medislot.billing.service.Bills;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import static org.junit.jupiter.api.Assertions.assertEquals;

// Verify HTTP health without connecting to a MySQL instance or applying migrations.
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration"
)
class BillingServiceApplicationTests {

    @MockitoBean private Bills bills;
    @MockitoBean private JwtDecoder jwtDecoder;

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
    void rejectsAnonymousPublicAndInternalRequests() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            var publicRequest = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/bills")).GET();
            var internalRequest = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/internal/v1/bills/check"))
                    .PUT(HttpRequest.BodyPublishers.noBody());
            assertEquals(401, client.send(publicRequest.build(), HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(401, client.send(internalRequest.build(), HttpResponse.BodyHandlers.discarding()).statusCode());
        }
    }
}
