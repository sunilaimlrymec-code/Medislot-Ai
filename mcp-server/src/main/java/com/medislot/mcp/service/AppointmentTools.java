package com.medislot.mcp.service;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import com.medislot.mcp.client.AppointmentClient;
import com.medislot.mcp.client.DoctorClient;
import com.medislot.mcp.client.BillingClient;
import com.medislot.mcp.client.ToolResponses.Operation;
import com.medislot.mcp.client.ToolResponses.ProposalRequest;
import feign.FeignException;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Component
public class AppointmentTools {
    private static final Instant MIN_DATE = Instant.parse("1000-01-01T00:00:00Z");
    private static final Instant MAX_DATE = Instant.parse("9999-12-31T23:59:59.999999Z");

    private final BillingClient billing;
    private final DoctorClient doctors;
    private final AppointmentClient appointments;
    private final JsonMapper json;
    private final String proposalToken;

    public AppointmentTools(BillingClient billing, DoctorClient doctors, AppointmentClient appointments, JsonMapper json,
            @Value("${MCP_APPOINTMENT_PROPOSAL_TOKEN:}") String proposalToken) {
        this.billing = billing;
        this.doctors = doctors;
        this.appointments = appointments;
        this.json = json;
        this.proposalToken = proposalToken;
    }

    @McpTool(name = "search_doctors", description = "Search doctors by optional specialization.",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true))
    public CallToolResult searchDoctors(
            @McpToolParam(description = "Specialization, up to 100 characters", required = false) String specialization,
            @McpToolParam(description = "Zero-based page, default 0", required = false) Integer page,
            @McpToolParam(description = "Page size 1–100, default 20", required = false) Integer size) {
        return call(false, bearer -> {
            if (specialization != null && specialization.length() > 100) { throw invalid(); }
            return doctors.search(bearer, specialization, page(page), size(size));
        });
    }

    @McpTool(name = "get_doctor_details", description = "Get a doctor's public profile and consultation fee.",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true))
    public CallToolResult getDoctorDetails(@McpToolParam(description = "Doctor UUID") String doctorId) {
        return call(false, bearer -> doctors.get(bearer, uuid(doctorId)));
    }

    @McpTool(name = "get_available_slots",
            description = "List a doctor's currently bookable slots within a UTC time range.",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true))
    public CallToolResult getAvailableSlots(@McpToolParam(description = "Doctor UUID") String doctorId,
            @McpToolParam(description = "Inclusive lower bound, ISO-8601 instant") String from,
            @McpToolParam(description = "Exclusive upper bound, ISO-8601 instant") String to,
            @McpToolParam(description = "Zero-based page, default 0", required = false) Integer page,
            @McpToolParam(description = "Page size 1–100, default 20", required = false) Integer size) {
        return call(false, bearer -> {
            if (from == null || to == null) { throw invalid(); }
            var start = Instant.parse(from);
            var end = Instant.parse(to);
            if (!start.isBefore(end) || start.isBefore(MIN_DATE) || end.isAfter(MAX_DATE)) { throw invalid(); }
            return appointments.slots(bearer, uuid(doctorId), start.toString(), end.toString(), page(page), size(size));
        });
    }

    @McpTool(name = "get_my_appointments", description = "List the authenticated patient's own appointments.",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true))
    public CallToolResult getMyAppointments(
            @McpToolParam(description = "Zero-based page, default 0", required = false) Integer page,
            @McpToolParam(description = "Page size 1–100, default 20", required = false) Integer size) {
        return call(true, bearer -> appointments.history(bearer, page(page), size(size)));
    }

    @McpTool(name = "get_my_bills", description = "List the authenticated patient's own bills.",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true))
    public CallToolResult getMyBills(
            @McpToolParam(description = "PENDING or PAID", required = false) String status,
            @McpToolParam(description = "Zero-based page, default 0", required = false) Integer page,
            @McpToolParam(description = "Page size 1-100, default 20", required = false) Integer size) {
        return call(true, bearer -> {
            if (status != null && !"PENDING".equals(status) && !"PAID".equals(status)) { throw invalid(); }
            return billing.history(bearer, status, page(page), size(size));
        });
    }

    @McpTool(name = "get_bill_details", description = "Read one bill owned by the authenticated patient.",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true))
    public CallToolResult getBillDetails(@McpToolParam(description = "Bill UUID") String billId) {
        return call(true, bearer -> billing.get(bearer, uuid(billId)));
    }

    @McpTool(name = "book_appointment", description = "Propose booking a slot for the authenticated patient. "
            + "Returns a proposal for the patient to confirm. Calling this tool does not book the slot.",
            annotations = @McpTool.McpAnnotations(destructiveHint = false))
    public CallToolResult bookAppointment(@McpToolParam(description = "Destination slot UUID") String slotId) {
        return propose(Operation.BOOK, null, slotId);
    }

    @McpTool(name = "cancel_appointment", description = "Propose cancelling an appointment owned by the authenticated "
            + "patient. Returns a proposal for patient confirmation.",
            annotations = @McpTool.McpAnnotations(destructiveHint = false))
    public CallToolResult cancelAppointment(@McpToolParam(description = "Appointment UUID") String appointmentId) {
        return propose(Operation.CANCEL, appointmentId, null);
    }

    @McpTool(name = "reschedule_appointment", description = "Propose moving an appointment owned by the authenticated "
            + "patient to a different slot with the same doctor. Returns a proposal for patient confirmation.",
            annotations = @McpTool.McpAnnotations(destructiveHint = false))
    public CallToolResult rescheduleAppointment(
            @McpToolParam(description = "Appointment UUID") String appointmentId,
            @McpToolParam(description = "Destination slot UUID") String slotId) {
        return propose(Operation.RESCHEDULE, appointmentId, slotId);
    }

    private CallToolResult propose(Operation operation, String appointmentId, String slotId) {
        return call(true, bearer -> {
            var request = new ProposalRequest(operation, operation == Operation.BOOK ? null : uuid(appointmentId),
                    operation == Operation.CANCEL ? null : uuid(slotId));
            if (proposalToken.isBlank()) { throw new ToolFailure("DEPENDENCY_UNAVAILABLE", "Proposals are unavailable."); }
            return appointments.propose(bearer, proposalToken, request);
        });
    }

    private CallToolResult call(boolean patientOnly, Function<String, Object> action) {
        try {
            // The synchronous WebMVC transport invokes tools on the authenticated request thread.
            var authentication = SecurityContextHolder.getContext().getAuthentication();
            if (!(authentication instanceof JwtAuthenticationToken jwt) || !jwt.isAuthenticated()) {
                return error("UNAUTHENTICATED", "Authentication is required.");
            }
            if (patientOnly && !"PATIENT".equals(jwt.getToken().getClaimAsString("role"))) {
                return error("FORBIDDEN", "Patient access is required.");
            }
            var value = action.apply("Bearer " + jwt.getToken().getTokenValue());
            if (value == null) { return error("DEPENDENCY_UNAVAILABLE", "The requested service is unavailable."); }
            Map<String, Object> structured = json.convertValue(value, new TypeReference<>() { });
            return CallToolResult.builder().structuredContent(structured)
                    .addTextContent(json.writeValueAsString(structured)).build();
        } catch (ToolFailure failure) {
            return error(failure.code, failure.getMessage());
        } catch (DateTimeParseException failure) {
            return error("INVALID_INPUT", "A valid ISO-8601 instant is required.");
        } catch (FeignException failure) {
            return switch (failure.status()) {
                case 400, 422 -> error("INVALID_INPUT", "The service rejected the input.");
                case 401 -> error("UNAUTHENTICATED", "Authentication is required.");
                case 403 -> error("FORBIDDEN", "Access is forbidden.");
                case 404 -> error("NOT_FOUND", "The requested resource was not found.");
                case 409 -> error("APPOINTMENT_CONFLICT", "The request conflicts with current availability or appointment state.");
                default -> error("DEPENDENCY_UNAVAILABLE", "The requested service is unavailable.");
            };
        } catch (RuntimeException failure) {
            return error("INTERNAL_ERROR", "The tool could not complete the request.");
        }
    }

    private CallToolResult error(String code, String message) {
        var structured = Map.of("code", code, "message", message);
        return CallToolResult.builder().isError(true).structuredContent(structured)
                .addTextContent(json.writeValueAsString(structured)).build();
    }

    private static UUID uuid(String input) {
        if (input == null || input.length() != 36) { throw invalid(); }
        try { return UUID.fromString(input); }
        catch (IllegalArgumentException failure) { throw invalid(); }
    }

    private static int page(Integer value) {
        if (value == null) { return 0; }
        if (value < 0 || value > 10000) { throw invalid(); }
        return value;
    }

    private static int size(Integer value) {
        if (value == null) { return 20; }
        if (value < 1 || value > 100) { throw invalid(); }
        return value;
    }

    private static ToolFailure invalid() {
        return new ToolFailure("INVALID_INPUT", "The tool parameters are invalid.");
    }

    private static final class ToolFailure extends RuntimeException {
        private final String code;

        private ToolFailure(String code, String message) {
            super(message);
            this.code = code;
        }
    }
}
