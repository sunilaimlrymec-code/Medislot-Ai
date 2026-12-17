package com.medislot.mcp;

import java.util.List;
import java.util.UUID;

import com.medislot.mcp.client.AppointmentClient;
import com.medislot.mcp.client.DoctorClient;
import com.medislot.mcp.client.BillingClient;
import com.medislot.mcp.client.ToolResponses.Page;
import com.medislot.mcp.client.ToolResponses.Operation;
import com.medislot.mcp.client.ToolResponses.Proposal;
import com.medislot.mcp.client.ToolResponses.ProposalRequest;
import feign.FeignException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.context.WebApplicationContext;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

// The downstream client is mocked. The approved fixture ID is only a header assertion value.
@SpringBootTest(properties = "MCP_APPOINTMENT_PROPOSAL_TOKEN=" + McpServerApplicationTests.FIXTURE_SLOT)
class McpServerApplicationTests {
    private static final String PATIENT_USER = "098e27f4-793f-4620-9de4-a525f0e118d7";
    static final String FIXTURE_SLOT = "46fd1bb5-0552-4194-afb5-5a46f12661ca";

    @Autowired tools.jackson.databind.json.JsonMapper json;
    @Autowired WebApplicationContext context;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean BillingClient billing;
    @MockitoBean DoctorClient doctors;
    @MockitoBean AppointmentClient appointments;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void healthIsPublicAndMcpRequiresAuthentication() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
        mvc.perform(rpc("tools/list", "{}")).andExpect(status().isUnauthorized());
    }

    @Test
    void registersExactlyTheNineToolsAndNoConfirmationOperation() throws Exception {
        mvc.perform(rpc("tools/list", "{}").with(patient()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.tools[*].name").value(containsInAnyOrder(
                        "search_doctors", "get_doctor_details", "get_available_slots", "get_my_appointments",
                        "get_my_bills", "get_bill_details", "book_appointment", "cancel_appointment", "reschedule_appointment")));
    }

    @Test
    void restrictsBillToolsAndForwardsOnlyPatientBearerAndValidatedParameters() throws Exception {
        var id = "c6231641-a0be-4256-9efa-25823e98d768";
        var args = "{\"billId\":\"" + id + "\"}";
        var admin = jwt().jwt(builder -> builder.claim("role", "ADMIN"));
        mvc.perform(call("get_my_bills", "{}").with(admin))
                .andExpect(jsonPath("$.result.structuredContent.code").value("FORBIDDEN"));
        mvc.perform(call("get_bill_details", args).with(admin))
                .andExpect(jsonPath("$.result.structuredContent.code").value("FORBIDDEN"));
        mvc.perform(call("get_my_bills", "{\"status\":\"CANCELLED\"}").with(patient()))
                .andExpect(jsonPath("$.result.structuredContent.code").value("INVALID_INPUT"));
        verifyNoInteractions(billing);
        when(billing.history("Bearer token", "PAID", 1, 20)).thenReturn(new Page<>(List.of(), 1, 20, 0));
        mvc.perform(call("get_my_bills", "{\"status\":\"PAID\",\"page\":1}").with(patient()))
                .andExpect(jsonPath("$.result.structuredContent.items").isEmpty());
        var missing = mock(FeignException.class);
        when(missing.status()).thenReturn(404);
        when(billing.get("Bearer token", UUID.fromString(id))).thenThrow(missing);
        mvc.perform(call("get_bill_details", args).with(patient()))
                .andExpect(jsonPath("$.result.structuredContent.code").value("NOT_FOUND"));
    }

    @Test
    void projectsOnlyBillingCardFieldsFromTheBillingResponse() throws Exception {
        // Reuse the Phase 8.2 pending invoice and its recorded verification timestamp.
        var bill = json.readValue("""
                {"id":"62e3b002-e43b-4c9a-a19a-7a76496ae1d0","amount":800.00,"currency":"INR",
                 "status":"PENDING","createdAt":"2026-12-12T18:31:41.4002476+05:30",
                 "patientId":"a4e13022-1dd5-49e3-b766-c97cf2919ac2"}
                """, com.medislot.mcp.client.ToolResponses.Bill.class);
        when(billing.get("Bearer token", UUID.fromString(bill.id()))).thenReturn(bill);
        mvc.perform(call("get_bill_details", "{\"billId\":\"" + bill.id() + "\"}").with(patient()))
                .andExpect(jsonPath("$.result.structuredContent.id").value(bill.id()))
                .andExpect(jsonPath("$.result.structuredContent.amount").isString())
                .andExpect(jsonPath("$.result.structuredContent.createdAt").isString())
                .andExpect(jsonPath("$.result.structuredContent.patientId").doesNotExist());
    }

    @Test
    void invokesHistoryWithAuthenticatedBearerAndDefaultPagination() throws Exception {
        when(appointments.history(anyString(), eq(0), eq(20))).thenReturn(new Page<>(List.of(), 0, 20, 0));
        mvc.perform(call("get_my_appointments", "{}").with(patient()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.structuredContent.totalElements").value(0))
                .andExpect(jsonPath("$.result.structuredContent.items").isArray());
        verify(appointments).history(eq("Bearer token"), eq(0), eq(20));
    }

    @Test
    void validatesArgumentsAndRejectsNonpatientsBeforeAnyDownstreamAppointmentCall() throws Exception {
        mvc.perform(call("get_my_appointments", "{\"size\":101}").with(patient()))
                .andExpect(jsonPath("$.result.structuredContent.code").value("INVALID_INPUT"));
        mvc.perform(call("get_my_appointments", "{}").with(jwt().jwt(builder -> builder.claim("role", "ADMIN"))))
                .andExpect(jsonPath("$.result.structuredContent.code").value("FORBIDDEN"));
        verifyNoInteractions(appointments);
    }

    @Test
    void bookingCallsOnlyThePrivateProposalClientWithTheAuthenticatedBearer() throws Exception {
        var request = new ProposalRequest(Operation.BOOK, null, UUID.fromString(FIXTURE_SLOT));
        when(appointments.propose("Bearer token", FIXTURE_SLOT, request))
                .thenReturn(new Proposal("CONFIRMATION_REQUIRED", null, "BOOK", null, null, null, null));
        mvc.perform(call("book_appointment", "{\"slotId\":\"%s\"}".formatted(FIXTURE_SLOT)).with(patient()))
                .andExpect(jsonPath("$.result.structuredContent.status").value("CONFIRMATION_REQUIRED"));
        verify(appointments).propose("Bearer token", FIXTURE_SLOT, request);
        verifyNoMoreInteractions(appointments);
    }

    @Test
    void returnsASanitizedToolErrorForAnUnavailableDependency() throws Exception {
        var failure = mock(FeignException.class);
        when(failure.status()).thenReturn(503);
        when(doctors.search(anyString(), isNull(), eq(0), eq(20))).thenThrow(failure);
        mvc.perform(call("search_doctors", "{}").with(patient()))
                .andExpect(jsonPath("$.result.isError").value(true))
                .andExpect(jsonPath("$.result.structuredContent.code").value("DEPENDENCY_UNAVAILABLE"));
    }

    private static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor patient() {
        return jwt().jwt(builder -> builder.subject(PATIENT_USER).claim("role", "PATIENT"));
    }

    private static MockHttpServletRequestBuilder call(String name, String arguments) {
        return rpc("tools/call", """
                {"name":"%s","arguments":%s}
                """.formatted(name, arguments));
    }

    private static MockHttpServletRequestBuilder rpc(String method, String params) {
        return post("/mcp").contentType("application/json").accept("application/json", "text/event-stream")
                .content("""
                        {"jsonrpc":"2.0","id":1,"method":"%s","params":%s}
                        """.formatted(method, params));
    }
}
