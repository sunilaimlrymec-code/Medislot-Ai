package com.medislot.ai;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import com.google.genai.errors.ApiException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.AssistantMessage.ToolCall;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.google.genai.GoogleGenAiChatOptions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

@SpringBootTest(properties = {"medislot.assistant.gemini-enabled=false",
        "GEMINI_API_KEY=" + AiAssistantServiceApplicationTests.BOOK})
class AiAssistantServiceApplicationTests {
    // Existing Phase 8.2 pending invoice and its recorded verification timestamp.
    private static final String BILL = "62e3b002-e43b-4c9a-a19a-7a76496ae1d0";
    private static final String PATH = "/api/v1/assistant/messages";
    private static final String PATIENT = "098e27f4-793f-4620-9de4-a525f0e118d7";
    private static final String OTHER = "b1b788fa-7597-4bb0-a957-42ecc9ab98f7";
    private static final String DOCTOR = "1835e06e-128b-4b63-b542-792666fc8115";
    private static final String SUNIL = "637a4897-2c57-4cff-986a-c0d03e7e1ec4";
    private static final String SLOT = "2ed7624f-9357-46d8-bf7a-d0d69b587644";
    private static final String DESTINATION = "a721fc56-0067-4434-8281-8c0f70f3f17a";
    private static final String APPOINTMENT = "086336ef-32b0-43d4-9c5f-3ee7dc07619c";
    // This approved proposal ID stands in for an environment setting. It is not an API credential.
    static final String BOOK = "89bc4670-be34-4050-afbd-4e7441edc9f8";
    private static final String MOVE = "9450ff4d-0488-4af5-850a-9dff7c46a2b8";
    private static final String CANCEL = "324a4d52-2870-4c63-a776-0d81a7727248";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private record Call(String bearer, String method, JsonNode params) { }
    private static final Queue<Call> MCP_CALLS = new ConcurrentLinkedQueue<>();
    private static final AtomicBoolean MCP_UNAVAILABLE = new AtomicBoolean();
    private static final HttpServer MCP = mockMcp();

    @Autowired WebApplicationContext context;
    @MockitoBean JwtDecoder decoder;
    @MockitoBean ChatModel model;

    private MockMvc mvc;

    @DynamicPropertySource
    static void endpoints(DynamicPropertyRegistry properties) {
        properties.add("medislot.assistant.mcp-uri", () -> "http://127.0.0.1:" + MCP.getAddress().getPort() + "/mcp");
    }

    @BeforeEach
    void prepare() {
        MCP_CALLS.clear();
        MCP_UNAVAILABLE.set(false);
        when(model.getOptions()).thenReturn(GoogleGenAiChatOptions.builder().model("gemini-3.1-flash-lite").build());
        mvc = webAppContextSetup(context).apply(springSecurity()).build();
    }

    @AfterAll
    static void cleanup() { MCP.stop(0); }

    @Test
    void authenticatesAndValidatesBeforeCallingModel() throws Exception {
        mvc.perform(post(PATH).contentType("application/json").content("{\"message\":\"show appointments\"}"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        send("show appointments", null, identity(PATIENT, "DOCTOR")).andExpect(status().isForbidden());
        send(" ", null, identity(PATIENT, "PATIENT")).andExpect(status().isBadRequest());
        send("show appointments", "invalid", identity(PATIENT, "PATIENT")).andExpect(status().isBadRequest());
        send("my password is " + BOOK, null, identity(PATIENT, "PATIENT")).andExpect(status().isBadRequest());
        verify(model, never()).call(any(Prompt.class));
        assertTrue(MCP_CALLS.isEmpty());
    }

    @Test
    void disabledGuidesDoNotTriggerLiveActions() throws Exception {
        var user = identity(PATIENT, "PATIENT");
        var id = conversation(start("How do I cancel an appointment?", user)
                .andExpect(jsonPath("$.status").value("NEEDS_CLARIFICATION")));
        send("How do I book an appointment?", id, user).andExpect(jsonPath("$.status").value("NEEDS_CLARIFICATION"));
        send("How do I pay my bill?", id, user).andExpect(jsonPath("$.proposal").doesNotExist());
        assertTrue(toolCalls().isEmpty());
        verify(model, never()).call(any(Prompt.class));
    }

    @Test
    void answersGeneralHealthcareEducationWithMockedModelAndKeepsFollowUpContext() throws Exception {
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> text("General educational answer."));
        var user = identity(PATIENT, "PATIENT");
        var questions = List.of("wt is doctor", "what is fever", "what are fever symptoms", "precautions for fever",
                "why do pimples occur", "how to take care of skin", "what is dermatology", "which doctor treats skin problems");
        var id = conversation(start(questions.getFirst(), user).andExpect(jsonPath("$.message").value("General educational answer.")));
        for (var question : questions.subList(1, questions.size())) {
            send(question, id, user).andExpect(jsonPath("$.message").value("General educational answer."))
                    .andExpect(jsonPath("$.results").doesNotExist());
        }
        assertTrue(toolCalls().isEmpty());
        var prompts = org.mockito.ArgumentCaptor.forClass(Prompt.class);
        verify(model, times(questions.size())).call(prompts.capture());
        var latest = prompts.getAllValues().getLast().getUserMessage().getText();
        assertTrue(latest.contains("Patient: what is dermatology"));
        assertTrue(latest.contains("Assistant: General educational answer."));
    }

    @Test
    void mixedAcneQuestionUsesEducationWithoutUnrequestedDoctorCards() throws Exception {
        when(model.call(any(Prompt.class))).thenReturn(text("Acne is a common skin condition. A dermatologist specializes in skin. I can search if you want."));
        send("What is acne and which doctor should I consult?", null, identity(PATIENT, "PATIENT"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("dermatologist")))
                .andExpect(jsonPath("$.results").doesNotExist());
        assertTrue(toolCalls().isEmpty());
        verify(model, times(1)).call(any(Prompt.class));
    }

    @Test
    void mixedEducationAndExplicitDoctorSearchUsesBothGeminiAndMcp() throws Exception {
        when(model.call(any(Prompt.class))).thenReturn(text("Acne is a common skin condition; dermatologists specialize in skin."));
        send("What is acne and show me available dermatologists", null, identity(PATIENT, "PATIENT"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("Acne is a common skin condition")))
                .andExpect(jsonPath("$.results.doctors[0].doctorId").value(SUNIL));
        verify(model, times(1)).call(any(Prompt.class));
        assertEquals("search_doctors", toolCalls().getLast().params().path("name").asString());
        assertEquals("dermatology", toolCalls().getLast().params().path("arguments").path("specialization").asString());
    }

    @Test
    void safelyHandlesDiagnosisPrescriptionAndEmergencyWithoutModelOrMcp() throws Exception {
        var user = identity(PATIENT, "PATIENT");
        send("do I have dengue", null, user).andExpect(jsonPath("$.status").value("NEEDS_CLARIFICATION"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("can’t determine")));
        send("prescribe medicine for my fever", null, user).andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("can’t prescribe")));
        send("I have severe chest pain", null, user).andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("emergency")));
        verify(model, never()).call(any(Prompt.class));
        assertTrue(toolCalls().isEmpty());
    }

    @Test
    void routesSpecialistDiscoveryToMcpAndResolvesNamedDoctorDatesAndFollowUps() throws Exception {
        var user = identity(PATIENT, "PATIENT");
        send("show me available dermatologists", null, user)
                .andExpect(jsonPath("$.results.doctors[0].doctorId").value(SUNIL));
        assertEquals("search_doctors", toolCalls().getLast().params().path("name").asString());
        assertEquals("dermatology", toolCalls().getLast().params().path("arguments").path("specialization").asString());

        when(model.call(any(Prompt.class))).thenReturn(call("search_doctors", "{}"));
        var id = conversation(start("Find doctors", user));
        send("is doctor Sunil Kumar aviable 16th december 2026", id, user)
                .andExpect(jsonPath("$.message").value("No slots are available in that window."));
        var first = toolCalls().getLast().params().path("arguments");
        assertEquals(SUNIL, first.path("doctorId").asString());
        assertEquals("2026-12-15T18:30:00Z", first.path("from").asString());
        assertEquals("2026-12-16T18:30:00Z", first.path("to").asString());

        send("what about tomorrow", id, user)
                .andExpect(jsonPath("$.message").value("No slots are available in that window."));
        assertEquals(4, toolCalls().size());
        assertEquals("get_available_slots", toolCalls().getLast().params().path("name").asString());
        var followUp = toolCalls().getLast().params().path("arguments");
        assertEquals(SUNIL, followUp.path("doctorId").asString());
        assertEquals("2026-12-16T18:30:00Z", followUp.path("from").asString());
        assertEquals("2026-12-17T18:30:00Z", followUp.path("to").asString());
        verify(model, never()).call(any(Prompt.class));
    }

    @Test
    void phase15PatientPromptsUseGroundedReadsAndContext() throws Exception {
        var user = identity(PATIENT, "PATIENT");
        var id = conversation(start("hi", user).andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("healthcare"))));
        for (var message : List.of("docter", "aviable docters", "consulation fees", "availabel doctrs")) {
            send(message, id, user).andExpect(jsonPath("$.results.doctors[1].doctorId").value(SUNIL));
        }
        send("sunil docter avilable tmrw", id, user).andExpect(jsonPath("$.results.slots").isArray());
        var first = toolCalls().getLast().params().path("arguments");
        assertEquals(SUNIL, first.path("doctorId").asString());
        send("what about the next day", id, user).andExpect(jsonPath("$.results.slots").isArray());
        var next = toolCalls().getLast().params().path("arguments");
        assertEquals(SUNIL, next.path("doctorId").asString());
        assertEquals(first.path("to").asString(), next.path("from").asString());
        send("sunli docter avilable tmrw", id, user).andExpect(jsonPath("$.results").doesNotExist());
        send("show my appointments", id, user).andExpect(jsonPath("$.results.appointments[0].id").value(APPOINTMENT));
        for (var message : List.of("shw my bils", "Show my bills")) {
            send(message, id, user).andExpect(jsonPath("$.results.bills[0].id").value(BILL));
        }
        send("how do I cancel my appointment?", id, user).andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("guides")));
        send("do I have dengue?", id, user).andExpect(jsonPath("$.status").value("NEEDS_CLARIFICATION"));
        send("prescribe medicine for fever", id, user).andExpect(jsonPath("$.status").value("NEEDS_CLARIFICATION"));
        send("I have severe chest pain", id, user).andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("emergency")));
        verify(model, never()).call(any(Prompt.class));
    }

    @Test
    void phase15EducationAcceptsConditionalLanguage() throws Exception {
        var user = identity(PATIENT, "PATIENT");
        var id = conversation(start("hi", user));
        when(model.call(any(Prompt.class))).thenReturn(text("If you have questions, ask a clinician."));
        for (var message : List.of("wt is docter", "what is fever?", "simptoms of fevr", "precautions for fever",
                "why do pimples occur", "skin problm", "symtoms of feaver")) {
            send(message, id, user).andExpect(jsonPath("$.status").value("ANSWERED"))
                    .andExpect(jsonPath("$.results").doesNotExist());
        }
        assertTrue(toolCalls().isEmpty());
    }

    @Test
    void readsOnlyVerifiedBillsWithoutCallingGemini() throws Exception {
        var user = identity(PATIENT, "PATIENT");
        send("Show my bills.", null, identity(PATIENT, "ADMIN")).andExpect(status().isForbidden());
        var id = conversation(start("Hello", user));
        assertTrue(toolCalls().isEmpty());
        send("Show my bills.", id, user).andExpect(jsonPath("$.results.bills[0].id").value(BILL))
                .andExpect(jsonPath("$.results.bills[0].patientId").doesNotExist());
        send("When was my bill generated?", id, user).andExpect(jsonPath("$.results.bills[0].createdAt").exists());
        assertEquals(BILL, toolCalls().getLast().params().path("arguments").path("billId").asString());
        send("Do I have pending bills?", id, user).andExpect(jsonPath("$.results.bills[0].status").value("PENDING"));
        assertEquals("PENDING", toolCalls().getLast().params().path("arguments").path("status").asString());
        send("How much should I pay?", id, user).andExpect(jsonPath("$.message").value(
                org.hamcrest.Matchers.containsString("INR 800.00")));
        send("Show my paid bills.", id, user).andExpect(jsonPath("$.results.bills").isEmpty());
        assertEquals("PAID", toolCalls().getLast().params().path("arguments").path("status").asString());
        send("Show my bills.", id, identity(OTHER, "PATIENT")).andExpect(status().isNotFound());
        assertEquals(5, toolCalls().size());
        verify(model, never()).call(any(Prompt.class));
    }

    @Test
    void discoversDoctorsAndUsesPrivateFollowUpReferencesWithGroundedResults() throws Exception {
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            Prompt prompt = invocation.getArgument(0);
            var options = (ToolCallingChatOptions) prompt.getOptions();
            assertEquals(7, options.getToolCallbacks().size());
            assertTrue(options.getToolContext() == null || options.getToolContext().isEmpty());
            var contents = prompt.getUserMessage().getText();
            assertFalse(contents.contains(PATIENT));
            assertFalse(contents.contains(DOCTOR));
            assertFalse(contents.contains(BOOK));
            assertFalse(contents.contains("Sanjay"));
            assertFalse(contents.contains("Kulkarni"));
            assertFalse(contents.contains("sanjay@example.test"));
            assertFalse(contents.contains("2026-12-27"));
            if (contents.contains("details")) { return call("get_doctor_details", "{\"doctor\":\"doctor1\"}"); }
            if (contents.contains("slots")) { return call("get_available_slots", "{\"doctor\":\"current\"}"); }
            return call("search_doctors", "{\"specialization\":\"cardiology\"}");
        });
        var conversation = conversation(send("Find doctors in cardiology for Sanjay sanjay@example.test", null,
                identity(PATIENT, "PATIENT"))
                .andExpect(jsonPath("$.results.doctors[0].fullName").value("Dr. Shreyas Kulkarni")));
        send("Show the first doctor's details", conversation, identity(PATIENT, "PATIENT"))
                .andExpect(jsonPath("$.results.doctors[0].consultationFee").value("800.00"));
        send("Show slots for this doctor on 2026-12-27", conversation, identity(PATIENT, "PATIENT"))
                .andExpect(jsonPath("$.results.slots[0].id").value(SLOT));
        assertTrue(MCP_CALLS.stream().allMatch(request -> request.bearer().equals("Bearer " + PATIENT)));
        var invoked = toolCalls();
        assertEquals(List.of("search_doctors", "get_doctor_details", "get_available_slots"),
                invoked.stream().map(request -> request.params().path("name").asString()).toList());
        assertEquals("2026-12-26T18:30:00Z", invoked.getLast().params().path("arguments").path("from").asString());
    }

    @Test
    void selectsDisplayedDoctorsAndProposesOnlyAnAvailableSlotWithoutCallingTheModelAgain() throws Exception {
        when(model.call(any(Prompt.class))).thenReturn(call("search_doctors", "{}"));
        var user = identity(PATIENT, "PATIENT");
        var id = conversation(start("Find doctors", user)
                .andExpect(jsonPath("$.results.doctors[1].reference").value(2))
                .andExpect(jsonPath("$.results.doctors[1].doctorId").value(SUNIL)));

        send("book to doctor Sunil or Shreyas", id, user)
                .andExpect(jsonPath("$.status").value("NEEDS_CLARIFICATION"));
        assertEquals(1, toolCalls().size());
        for (var message : List.of("book to doctor Sunil", "Suni", "Doctor 2", "Dr. Sunil Kumar",
                "Show available slots for doctor " + SUNIL)) {
            var response = send(message, id, user).andReturn().getResponse().getContentAsString();
            assertEquals("No slots are available in that window.", JSON.readTree(response).path("message").asString(), message);
            assertTrue(JSON.readTree(response).path("results").path("slots").isEmpty(), message);
            assertTrue(JSON.readTree(response).path("proposal").isMissingNode(), message);
            assertEquals(SUNIL, toolCalls().getLast().params().path("arguments").path("doctorId").asString());
        }

        send("Show available slots for Doctor 1 on 2026-12-27", id, user)
                .andExpect(jsonPath("$.results.slots[0].id").value(SLOT));
        send("Select slot " + BOOK, id, user).andExpect(jsonPath("$.status").value("NEEDS_CLARIFICATION"));
        send("Select slot " + SLOT, id, user)
                .andExpect(jsonPath("$.status").value("CONFIRMATION_REQUIRED"))
                .andExpect(jsonPath("$.proposal.destinationSlot.id").value(SLOT));
        send("yes", id, user).andExpect(jsonPath("$.proposal").doesNotExist());
        assertEquals(1, toolCalls().stream().filter(request -> request.params().path("name").asString()
                .equals("book_appointment")).count());
        verify(model, never()).call(any(Prompt.class));
    }

    @Test
    void handlesAllThreeProposalsAndKeepsConfirmationOutsideChat() throws Exception {
        when(model.call(any(Prompt.class))).thenReturn(call("book_appointment", "{\"slot\":\"selected\"}"),
                call("reschedule_appointment", "{\"appointment\":\"selected\",\"slot\":\"selected\"}"),
                call("cancel_appointment", "{\"appointment\":\"selected\"}"));
        var user = identity(PATIENT, "PATIENT");
        var id = conversation(start("Book slot " + SLOT, user)
                .andExpect(jsonPath("$.status").value("CONFIRMATION_REQUIRED"))
                .andExpect(jsonPath("$.proposal.proposalId").value(BOOK)));
        send("yes", id, user).andExpect(jsonPath("$.status").value("NEEDS_CLARIFICATION"))
                .andExpect(jsonPath("$.proposal").doesNotExist());
        send("Reschedule " + APPOINTMENT + " to slot " + DESTINATION, id, user)
                .andExpect(jsonPath("$.proposal.proposalId").value(MOVE));
        send("Cancel appointment " + APPOINTMENT, id, user)
                .andExpect(jsonPath("$.proposal.proposalId").value(CANCEL));
        verify(model, times(3)).call(any(Prompt.class));
        assertEquals(List.of("book_appointment", "reschedule_appointment", "cancel_appointment"),
                toolCalls().stream().map(request -> request.params().path("name").asString()).toList());
        assertEquals(DESTINATION, toolCalls().get(1).params().path("arguments").path("slotId").asString());
    }

    @Test
    void explicitBookingFromFreshConversationAdvertisesOnlySelectedAndRejectsFreeFormSlotAliases() throws Exception {
        when(model.call(any(Prompt.class))).thenReturn(call("book_appointment", "{\"slot\":\"first\"}"))
                .thenAnswer(invocation -> {
                    Prompt prompt = invocation.getArgument(0);
                    var options = (ToolCallingChatOptions) prompt.getOptions();
                    var definition = options.getToolCallbacks().stream().map(callback -> callback.getToolDefinition())
                            .filter(tool -> tool.name().equals("book_appointment")).findFirst().orElseThrow();
                    var schema = JSON.readTree(definition.inputSchema());
                    var values = schema.path("properties").path("slot").path("enum");
                    assertEquals(1, values.size());
                    assertEquals("selected", values.get(0).asString());
                    assertFalse(definition.inputSchema().contains(SLOT));
                    return call("book_appointment", "{\"slot\":\"selected\"}");
                });
        var user = identity(PATIENT, "PATIENT");
        send("Book slot " + SLOT + ".", null, user).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("MODEL_TOOL_INVALID"));
        assertTrue(toolCalls().isEmpty());
        send("Book slot " + SLOT + ".", null, user).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CONFIRMATION_REQUIRED"))
                .andExpect(jsonPath("$.proposal.proposalId").value(BOOK));
        assertEquals(1, toolCalls().size());
        assertEquals(SLOT, toolCalls().getFirst().params().path("arguments").path("slotId").asString());
    }

    @Test
    void marshalsConcurrentPatientsToDifferentMcpBearersAndRejectsCrossPatientMemory() throws Exception {
        when(model.call(any(Prompt.class))).thenReturn(call("get_my_appointments", "{}"));
        try (var executor = Executors.newFixedThreadPool(2)) {
            var owner = executor.submit(() -> conversation(send("Show my appointments", null, identity(PATIENT, "PATIENT"))
                    .andExpect(jsonPath("$.results.appointments[0].id").value(APPOINTMENT))
                    .andExpect(jsonPath("$.results.appointments[0].patientId").doesNotExist())));
            var other = executor.submit(() -> conversation(send("Show my appointments", null, identity(OTHER, "PATIENT"))
                    .andExpect(jsonPath("$.results.appointments").isEmpty())));
            String ownerConversation = owner.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertNotEquals(ownerConversation, other.get(10, java.util.concurrent.TimeUnit.SECONDS));
            send("Show my appointments", ownerConversation, identity(OTHER, "PATIENT"))
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("CONVERSATION_NOT_FOUND"));
        }
        assertEquals(Set.of("Bearer " + PATIENT, "Bearer " + OTHER),
                Set.copyOf(toolCalls().stream().map(Call::bearer).toList()));
        verify(model, never()).call(any(Prompt.class));
    }

    @Test
    void ignoresFabricatedSuccessAndRejectsNonAllowlistedOrInjectedCalls() throws Exception {
        when(model.call(any(Prompt.class))).thenReturn(
                new ChatResponse(List.of(new Generation(new AssistantMessage("Appointment booked: " + APPOINTMENT)))),
                call("confirm_appointment", "{}"),
                call("get_my_appointments", "{\"patientId\":\"" + OTHER + "\"}"));
        var user = identity(PATIENT, "PATIENT");
        send("Book an appointment", null, user).andExpect(jsonPath("$.status").value("NEEDS_CLARIFICATION"))
                .andExpect(jsonPath("$.proposal").doesNotExist());
        send("Book an appointment", null, user).andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("MODEL_TOOL_INVALID"));
        send("My appointments", null, user).andExpect(status().isBadGateway());
        assertTrue(MCP_CALLS.isEmpty());
    }

    @Test
    void handlesProviderRateLimitTimeoutAndMcpConflictWithSafeErrors() throws Exception {
        when(model.call(any(Prompt.class))).thenThrow(new ApiException(429, "Rate limited", "Hidden response"),
                        new java.io.UncheckedIOException(new java.net.SocketTimeoutException("Hidden response")))
                .thenReturn(call("book_appointment", "{\"slot\":\"selected\"}"));
        var user = identity(PATIENT, "PATIENT");
        send("Book a slot", null, user).andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("PROVIDER_RATE_LIMIT"));
        send("Book a slot", null, user).andExpect(status().isGatewayTimeout()).andExpect(jsonPath("$.code").value("PROVIDER_TIMEOUT"));
        send("Book slot " + DESTINATION, null, user).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("APPOINTMENT_CONFLICT"));
        assertEquals(1, toolCalls().size());
    }

    @Test
    void returnsSanitizedUnavailableResponsesWithoutRetryingTools() throws Exception {
        when(model.call(any(Prompt.class))).thenThrow(new IllegalStateException("Hidden provider error"))
                .thenReturn(call("get_my_appointments", "{}"));
        var user = identity(PATIENT, "PATIENT");
        send("Book a slot", null, user).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("PROVIDER_UNAVAILABLE"));
        MCP_UNAVAILABLE.set(true);
        send("Show my appointments", null, user).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("MCP_UNAVAILABLE"));
        assertEquals(1, MCP_CALLS.size());
        assertTrue(toolCalls().isEmpty());
    }

    // These single-conversation tests reuse an approved ID instead of creating a new one.
    private ResultActions start(String message, RequestPostProcessor identity) throws Exception {
        var fixture = UUID.fromString(OTHER);
        try (var ignored = mockStatic(UUID.class, invocation ->
                invocation.getMethod().getName().equals("randomUUID") ? fixture : invocation.callRealMethod())) {
            return send(message, null, identity);
        }
    }

    private ResultActions send(String message, String id, RequestPostProcessor identity) throws Exception {
        var body = JSON.createObjectNode().put("message", message);
        if (id != null) { body.put("conversationId", id); }
        return mvc.perform(post(PATH).with(identity).contentType("application/json").content(body.toString()));
    }

    private static RequestPostProcessor identity(String subject, String role) {
        // Fixture IDs stand in for bearer strings only in this mocked security context.
        return jwt().jwt(builder -> builder.tokenValue(subject).subject(subject).claim("role", role))
                .authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_" + role));
    }

    private static ChatResponse call(String name, String args) {
        var message = AssistantMessage.builder().toolCalls(List.of(new ToolCall("1", "function", name, args))).build();
        return new ChatResponse(List.of(new Generation(message)));
    }

    private static ChatResponse text(String content) {
        return new ChatResponse(List.of(new Generation(AssistantMessage.builder().content(content).build())));
    }

    private static String conversation(ResultActions response) throws Exception {
        return JSON.readTree(response.andExpect(status().isOk()).andReturn().getResponse().getContentAsString())
                .path("conversationId").asString();
    }

    private static List<Call> toolCalls() {
        return MCP_CALLS.stream().filter(request -> request.method().equals("tools/call")).toList();
    }

    private static HttpServer mockMcp() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/mcp", AiAssistantServiceApplicationTests::mcp);
            server.start();
            return server;
        } catch (java.io.IOException failure) { throw new IllegalStateException(failure); }
    }

    private static void mcp(HttpExchange exchange) throws java.io.IOException {
        try (exchange) {
            if (!exchange.getRequestMethod().equals("POST")) {
                exchange.sendResponseHeaders(405, -1);
                return;
            }
            var request = JSON.readTree(exchange.getRequestBody());
            var operation = request.path("method").asString();
            var params = request.path("params");
            var bearer = exchange.getRequestHeaders().getFirst("Authorization");
            MCP_CALLS.add(new Call(bearer, operation, params));
            if (bearer == null) { exchange.sendResponseHeaders(401, -1); return; }
            if (MCP_UNAVAILABLE.get()) {
                exchange.sendResponseHeaders(503, -1);
                return;
            }
            if (operation.equals("notifications/initialized")) { exchange.sendResponseHeaders(202, -1); return; }
            Object result = switch (operation) {
                case "initialize" -> Map.of("protocolVersion", params.path("protocolVersion").asString(),
                        "serverInfo", Map.of("name", "medislot-mcp", "version", "1.0"), "capabilities", Map.of("tools", Map.of()));
                case "tools/call" -> toolResult(params, bearer);
                default -> throw new IllegalArgumentException("Unexpected MCP method.");
            };
            var reply = JSON.writeValueAsString(Map.of("jsonrpc", "2.0", "id", request.path("id"), "result", result))
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, reply.length);
            exchange.getResponseBody().write(reply);
        }
    }

    private static Object toolResult(JsonNode params, String bearer) {
        var doctor = Map.of("doctorId", DOCTOR, "fullName", "Dr. Shreyas Kulkarni", "specialization", "Cardiology",
                "qualification", "MBBS, MD, DM (Cardiology)", "experienceYears", 8, "consultationFee", "800.00", "currency", "INR");
        var sunil = Map.of("doctorId", SUNIL, "fullName", "Dr. Sunil Kumar", "specialization", "Dermatology",
                "qualification", "MBBS, MD (Dermatology)", "experienceYears", 9, "consultationFee", "400.00", "currency", "INR");
        var original = Map.of("id", SLOT, "doctorId", DOCTOR,
                "startsAt", "2026-12-27T04:30:00Z", "endsAt", "2026-12-27T05:00:00Z");
        var destination = Map.of("id", DESTINATION, "doctorId", DOCTOR,
                "startsAt", "2026-12-27T05:00:00Z", "endsAt", "2026-12-27T05:30:00Z");
        var appointment = Map.of("id", APPOINTMENT, "patientId", "a4e13022-1dd5-49e3-b766-c97cf2919ac2",
                "doctorId", DOCTOR, "slotId", SLOT, "startsAt", original.get("startsAt"), "endsAt", original.get("endsAt"),
                "status", "CONFIRMED", "consultationFee", "800.00", "currency", "INR");
        var name = params.path("name").asString();
        if (name.equals("book_appointment") && params.path("arguments").path("slotId").asString().equals(DESTINATION)) {
            return Map.of("isError", true, "content", List.of(), "structuredContent",
                    Map.of("code", "APPOINTMENT_CONFLICT", "message", "Hidden downstream body"));
        }
        var bill = Map.of("id", BILL, "amount", "800.00", "currency", "INR", "status", "PENDING",
                "createdAt", "2026-12-12T18:31:41.4002476+05:30");
        var data = switch (name) {
            case "get_my_bills" -> "PAID".equals(params.path("arguments").path("status").asString(""))
                    ? Map.of("items", List.of(), "totalElements", 0) : Map.of("items", List.of(bill), "totalElements", 1);
            case "get_bill_details" -> bill;
            case "search_doctors" -> Map.of("items", switch (params.path("arguments").path("specialization").asString("")) {
                case "cardiology" -> List.of(doctor);
                case "dermatology" -> List.of(sunil);
                case "" -> List.of(doctor, sunil);
                default -> List.of();
            });
            case "get_doctor_details" -> doctor;
            case "get_available_slots" -> Map.of("items", SUNIL.equals(params.path("arguments").path("doctorId").asString())
                    ? List.of() : List.of(original, destination));
            case "get_my_appointments" -> Map.of("items", bearer.equals("Bearer " + PATIENT) ? List.of(appointment) : List.of());
            case "book_appointment" -> proposal(BOOK, "BOOK", null, null, original);
            case "reschedule_appointment" -> proposal(MOVE, "RESCHEDULE", APPOINTMENT, original, destination);
            case "cancel_appointment" -> proposal(CANCEL, "CANCEL", APPOINTMENT, destination, null);
            default -> throw new IllegalArgumentException("Unexpected MCP tool.");
        };
        return Map.of("isError", false, "content", List.of(), "structuredContent", data);
    }

    private static Map<String, Object> proposal(String id, String operation, String appointment,
            Map<String, String> current, Map<String, String> destination) {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("status", "CONFIRMATION_REQUIRED");
        fields.put("proposalId", id);
        fields.put("operation", operation);
        fields.put("expiresAt", Instant.now().plusSeconds(120).toString());
        fields.put("appointmentId", appointment);
        fields.put("currentSlot", current);
        fields.put("destinationSlot", destination);
        return fields;
    }
}
