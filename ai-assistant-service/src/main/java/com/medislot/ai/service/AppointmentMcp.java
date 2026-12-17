package com.medislot.ai.service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeoutException;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public class AppointmentMcp {
    static final Set<String> MODEL_TOOLS = Set.of("search_doctors", "get_doctor_details", "get_available_slots",
            "get_my_appointments", "book_appointment", "reschedule_appointment", "cancel_appointment");
    // Billing is routed locally. Never advertise these tools or send bill references to Gemini.
    private static final Set<String> BILLING_TOOLS = Set.of("get_my_bills", "get_bill_details");
    private final URI endpoint;
    private final JsonMapper json;

    public AppointmentMcp(@Value("${medislot.assistant.mcp-uri}") URI endpoint, JsonMapper json) {
        boolean loopback = Set.of("127.0.0.1", "localhost", "[::1]").contains(
                endpoint.getHost() == null ? "" : endpoint.getHost());
        if (endpoint.getHost() == null || !"/mcp".equals(endpoint.getRawPath()) || endpoint.getUserInfo() != null
                || endpoint.getQuery() != null || endpoint.getFragment() != null
                || !("https".equals(endpoint.getScheme()) || (loopback && "http".equals(endpoint.getScheme())))) {
            throw new IllegalArgumentException("Configure MCP_SERVER_URL as a loopback HTTP or internal HTTPS /mcp endpoint.");
        }
        this.endpoint = endpoint;
        this.json = json;
    }

    McpSyncClient open(String token) {
        var transport = HttpClientStreamableHttpTransport.builder(endpoint.resolve("/").toString())
                .endpoint("/mcp")
                .clientBuilder(HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER))
                .requestBuilder(HttpRequest.newBuilder().header("Authorization", "Bearer " + token)
                        .timeout(Duration.ofSeconds(3)))
                .connectTimeout(Duration.ofSeconds(2))
                .openConnectionOnStartup(false).resumableStreams(false).maxResponseSize(128 * 1024)
                .build();
        return McpClient.sync(transport).initializationTimeout(Duration.ofSeconds(3))
                .requestTimeout(Duration.ofSeconds(3)).build();
    }

    JsonNode call(McpSyncClient client, String name, Map<String, Object> arguments) {
        if (!MODEL_TOOLS.contains(name) && !BILLING_TOOLS.contains(name)) { throw invalidResponse(); }
        try {
            if (!client.isInitialized()) { client.initialize(); }
            var result = client.callTool(new CallToolRequest(name, arguments));
            if (result == null || result.structuredContent() == null) { throw invalidResponse(); }
            var data = json.valueToTree(result.structuredContent());
            if (!data.isObject()) { throw invalidResponse(); }
            if (Boolean.TRUE.equals(result.isError())) { throw toolError(data.path("code").asString("")); }
            return data;
        } catch (AssistantFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            if (hasTimeout(failure)) {
                throw new AssistantFailure(HttpStatus.GATEWAY_TIMEOUT, "MCP_TIMEOUT", "The assistant tools timed out.");
            }
            throw new AssistantFailure(HttpStatus.SERVICE_UNAVAILABLE, "MCP_UNAVAILABLE", "The assistant tools are unavailable.");
        }
    }

    static boolean hasTimeout(Throwable failure) {
        for (var cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof TimeoutException || cause instanceof java.net.http.HttpTimeoutException
                    || cause instanceof java.net.SocketTimeoutException) { return true; }
        }
        return false;
    }

    static AssistantFailure invalidResponse() {
        return new AssistantFailure(HttpStatus.BAD_GATEWAY, "MCP_INVALID_RESPONSE", "The assistant tools returned an unexpected result.");
    }

    private static AssistantFailure toolError(String code) {
        return switch (code) {
            case "UNAUTHENTICATED" -> new AssistantFailure(HttpStatus.UNAUTHORIZED, code, "Sign in again.");
            case "FORBIDDEN" -> new AssistantFailure(HttpStatus.FORBIDDEN, code, "Access is forbidden.");
            case "NOT_FOUND" -> new AssistantFailure(HttpStatus.NOT_FOUND, code, "The requested resource was not found.");
            case "APPOINTMENT_CONFLICT" -> new AssistantFailure(HttpStatus.CONFLICT, code,
                    "Availability or appointment state changed. Refresh the details before trying again.");
            case "INVALID_INPUT" -> new AssistantFailure(HttpStatus.BAD_REQUEST, code, "Check the appointment details and try again.");
            default -> new AssistantFailure(HttpStatus.SERVICE_UNAVAILABLE, "MCP_UNAVAILABLE", "The assistant tools are unavailable.");
        };
    }
}
