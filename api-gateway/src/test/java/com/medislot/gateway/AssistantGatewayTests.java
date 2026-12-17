package com.medislot.gateway;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import reactor.core.publisher.Mono;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AssistantGatewayTests {
    private static final String PATIENT = "098e27f4-793f-4620-9de4-a525f0e118d7";
    private static final String DOCTOR = "1835e06e-128b-4b63-b542-792666fc8115";
    private static final String PATH = "/api/v1/assistant/messages";
    private static final AtomicReference<String> BEARER = new AtomicReference<>();
    private static final HttpServer ASSISTANT = startStub();

    @LocalServerPort int port;
    @MockitoBean ReactiveJwtDecoder decoder;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("ASSISTANT_SERVICE_URL", () -> "http://127.0.0.1:" + ASSISTANT.getAddress().getPort());
    }

    @AfterAll
    static void cleanup() { ASSISTANT.stop(0); }

    @Test
    void assistantRouteForwardsOnlyAuthenticatedPatientsAndPreservesBearer() throws Exception {
        when(decoder.decode(PATIENT)).thenReturn(Mono.just(identity(PATIENT, "PATIENT")));
        when(decoder.decode(DOCTOR)).thenReturn(Mono.just(identity(DOCTOR, "DOCTOR")));
        try (var client = HttpClient.newHttpClient()) {
            assertEquals(401, client.send(request(null), HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals(403, client.send(request(DOCTOR), HttpResponse.BodyHandlers.discarding()).statusCode());
            assertNull(BEARER.get());
            assertEquals(204, client.send(request(PATIENT), HttpResponse.BodyHandlers.discarding()).statusCode());
            assertEquals("Bearer " + PATIENT, BEARER.get());
        }
    }

    private HttpRequest request(String token) {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + PATH))
                .POST(HttpRequest.BodyPublishers.noBody());
        if (token != null) { request.header("Authorization", "Bearer " + token); }
        return request.build();
    }

    private static Jwt identity(String fixture, String role) {
        return Jwt.withTokenValue(fixture).header("alg", "HS256").subject(fixture).claim("role", role).build();
    }

    private static HttpServer startStub() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext(PATH, request -> {
                try (request) {
                    BEARER.set(request.getRequestHeaders().getFirst("Authorization"));
                    request.sendResponseHeaders(204, -1);
                }
            });
            server.start();
            return server;
        } catch (java.io.IOException failure) { throw new IllegalStateException(failure); }
    }
}
