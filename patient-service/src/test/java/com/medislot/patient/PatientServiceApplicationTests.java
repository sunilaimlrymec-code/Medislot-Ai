package com.medislot.patient;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

import com.medislot.patient.entity.Patient;
import com.medislot.patient.entity.Role;
import com.medislot.patient.entity.UserAccount;
import com.medislot.patient.repository.PatientRepository;
import com.medislot.patient.repository.UserAccountRepository;
import com.medislot.patient.security.AccessTokens;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// Real HTTP, security filters, BCrypt and JWT. The two persistence repositories are mocks.
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
            "MEDISLOT_BOOTSTRAP_ADMIN_ENABLED=false"
        }
)
class PatientServiceApplicationTests {
    private static final String PASSWORD = "fictional-long-password";
    private static final String EMAIL = "patient@example.test";
    private static final String ADMIN_PATIENTS = "/api/v1/admin/patients";
    private static final String ACCOUNT_CONTEXT = "/internal/v1/accounts/me";
    private static final String REGISTER = """
            {"email":"patient@example.test","password":"fictional-long-password","displayName":"Test Patient"}
            """;
    private static final String LOGIN = """
            {"email":"patient@example.test","password":"fictional-long-password"}
            """;
    private static final String DOCTOR_REQUEST = """
            {"email":"doctor@example.test","password":"fictional-doctor-password"}
            """;

    private final ObjectMapper json = new ObjectMapper();
    private final PasswordEncoder passwords;
    private final JwtEncoder encoder;
    private final JwtDecoder decoder;
    private final AccessTokens tokens;

    @LocalServerPort
    private int port;

    @MockitoBean
    private UserAccountRepository accounts;

    @MockitoBean
    private PatientRepository patients;

    @Autowired
    PatientServiceApplicationTests(PasswordEncoder passwords, JwtEncoder encoder, JwtDecoder decoder,
                                   AccessTokens tokens) {
        this.passwords = passwords;
        this.encoder = encoder;
        this.decoder = decoder;
        this.tokens = tokens;
    }

    private static final String DOCTOR_SERVICE_TOKEN = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(new java.security.SecureRandom().generateSeed(32));

    @DynamicPropertySource
    static void testKey(DynamicPropertyRegistry registry) {
        String key = Base64.getEncoder().encodeToString(new java.security.SecureRandom().generateSeed(32));
        registry.add("JWT_SIGNING_KEY", () -> key);
        registry.add("DOCTOR_IDENTITY_TOKEN", () -> DOCTOR_SERVICE_TOKEN);
    }

    @Test
    void patientDirectoryAndChangesRequireAnAdmin() throws Exception {
        assertProblem(get(ADMIN_PATIENTS, null), 401, "UNAUTHORIZED");
        String id = "a4e13022-1dd5-49e3-b766-c97cf2919ac2";
        for (Role role : List.of(Role.PATIENT, Role.DOCTOR)) {
            String bearer = tokens.issue(account(role)).accessToken();
            assertProblem(get(ADMIN_PATIENTS, bearer), 403, "FORBIDDEN");
            assertProblem(get(ADMIN_PATIENTS + "/" + id, bearer), 403, "FORBIDDEN");
            assertProblem(write("PUT", ADMIN_PATIENTS + "/" + id, "{}", bearer), 403, "FORBIDDEN");
            assertProblem(write("PATCH", ADMIN_PATIENTS + "/" + id + "/status", "{}", bearer), 403, "FORBIDDEN");
        }
    }

    @Test
    void adminCanFilterViewAndEditWithoutReassigningPatientOrExposingCredentials() throws Exception {
        var admin = account(Role.ADMIN);
        var user = account(Role.PATIENT);
        var patient = new Patient(user, "Test Patient");
        var bearer = tokens.issue(admin).accessToken();
        when(accounts.findById(admin.getId())).thenReturn(Optional.of(admin));
        when(patients.findDirectory(eq("patient@example.test"), eq(true), any(Pageable.class)))
                .thenAnswer(call -> new PageImpl<>(List.of(patient), call.getArgument(2), 21));
        when(patients.findDirectoryPatient(patient.getId())).thenReturn(Optional.of(patient));
        when(patients.lockDirectoryPatient(patient.getId())).thenReturn(Optional.of(patient));

        var page = get(ADMIN_PATIENTS + "?search=PATIENT@example.test&status=ACTIVE&page=2&size=10", bearer);
        assertEquals(200, page.statusCode());
        assertEquals(21, body(page).path("totalElements").asInt());
        assertEquals(patient.getId(), body(page).path("items").get(0).path("patientId").asString());
        var path = ADMIN_PATIENTS + "/" + patient.getId();
        var result = get(path, bearer);
        assertEquals("no-store", result.headers().firstValue("Cache-Control").orElseThrow());
        assertFalse(result.body().contains(user.getPasswordHash()));
        assertFalse(body(result).has("passwordHash"));
        assertProblem(get(ADMIN_PATIENTS + "?size=0", bearer), 400, "INVALID_INPUT");

        String edit = """
                {"displayName":"Updated Patient","email":"DOCTOR@example.test","phone":"+91 1234567890",
                 "dateOfBirth":"2000-01-01","confirmed":true}
                """;
        when(accounts.existsByEmailAndIdNot("doctor@example.test", user.getId())).thenReturn(true, false);
        assertProblem(write("PUT", path, edit.replace("true", "false"), bearer), 400, "INVALID_INPUT");
        assertProblem(write("PUT", path, edit, bearer), 409, "DUPLICATE_EMAIL");
        assertEquals("Test Patient", patient.getFullName());
        var updated = write("PUT", path, edit, bearer);
        assertEquals(200, updated.statusCode());
        assertEquals("Updated Patient", body(updated).path("displayName").asString());
        assertEquals("doctor@example.test", body(updated).path("email").asString());
        assertEquals("+91 1234567890", body(updated).path("phone").asString());
        assertEquals("2000-01-01", body(updated).path("dateOfBirth").asString());
        assertEquals(patient.getId(), body(updated).path("patientId").asString());
        assertEquals(user.getId(), patient.getUser().getId());
        assertTrue(passwords.matches(PASSWORD, user.getPasswordHash()));
    }

    @Test
    void deactivationRejectsLoginAndRevokesOldBearerEvenAfterReactivation() throws Exception {
        var admin = account(Role.ADMIN);
        var user = account(Role.PATIENT);
        var patient = new Patient(user, "Test Patient");
        var adminBearer = tokens.issue(admin).accessToken();
        var originalBearer = tokens.issue(user).accessToken();
        when(accounts.findById(admin.getId())).thenReturn(Optional.of(admin));
        when(accounts.findById(user.getId())).thenReturn(Optional.of(user));
        when(accounts.findByEmail(EMAIL)).thenReturn(Optional.of(user));
        when(patients.findByUser_Id(user.getId())).thenReturn(Optional.of(patient));
        when(patients.lockDirectoryPatient(patient.getId())).thenReturn(Optional.of(patient));
        var status = ADMIN_PATIENTS + "/" + patient.getId() + "/status";
        assertEquals(200, get(ACCOUNT_CONTEXT, originalBearer).statusCode());
        assertProblem(write("PATCH", status, "{\"active\":false,\"confirmed\":false}", adminBearer), 400, "INVALID_INPUT");
        assertTrue(user.isActive());
        assertEquals(200, write("PATCH", status, "{\"active\":false,\"confirmed\":true}", adminBearer).statusCode());
        assertProblem(post("/api/v1/auth/login", LOGIN, null), 401, "INVALID_CREDENTIALS");
        assertProblem(get(ACCOUNT_CONTEXT, originalBearer), 401, "UNAUTHORIZED");
        assertProblem(get("/api/v1/patients/me", originalBearer), 401, "UNAUTHORIZED");

        assertEquals(200, write("PATCH", status, "{\"active\":true,\"confirmed\":true}", adminBearer).statusCode());
        assertProblem(get(ACCOUNT_CONTEXT, originalBearer), 401, "UNAUTHORIZED");
        var login = post("/api/v1/auth/login", LOGIN, null);
        assertEquals(200, login.statusCode());
        var context = get(ACCOUNT_CONTEXT, body(login).path("accessToken").asString());
        assertEquals(200, context.statusCode());
        assertEquals(patient.getId(), body(context).path("patientId").asString());
        verify(patients, never()).delete(any(Patient.class));
    }

    @Test
    void internalDoctorVerificationRequiresServiceCredentialAndCurrentDoctorAccount() throws Exception {
        final String path = "/internal/v1/accounts/doctor";
        var doctor = account(Role.DOCTOR);
        String bearer = tokens.issue(doctor).accessToken();
        assertProblem(get(path, bearer), 403, "FORBIDDEN");

        var authorizedRequest = request(path, bearer).header("X-Doctor-Service-Token", DOCTOR_SERVICE_TOKEN).GET().build();
        when(accounts.findById(doctor.getId())).thenReturn(Optional.of(doctor));
        assertEquals(204, send(authorizedRequest).statusCode());
        when(accounts.findById(doctor.getId())).thenReturn(Optional.empty());
        assertProblem(send(authorizedRequest), 403, "FORBIDDEN");
    }

    @Test
    void healthEndpointReportsUp() throws Exception {
        var response = get("/actuator/health", null);
        assertEquals(200, response.statusCode());
        assertEquals("{\"status\":\"UP\"}", response.body());
    }

    @Test
    void registersPatientAndStoresOnlyBCryptHash() throws Exception {
        when(accounts.saveAndFlush(any(UserAccount.class))).thenAnswer(call -> call.getArgument(0));
        when(patients.save(any(Patient.class))).thenAnswer(call -> call.getArgument(0));

        var response = post("/api/v1/auth/register", REGISTER, null);

        assertEquals(201, response.statusCode());
        var account = ArgumentCaptor.forClass(UserAccount.class);
        verify(accounts).saveAndFlush(account.capture());
        assertEquals(Role.PATIENT, account.getValue().getRole());
        assertTrue(passwords.matches(PASSWORD, account.getValue().getPasswordHash()));
        assertFalse(response.body().contains(account.getValue().getPasswordHash()));
        assertFalse(body(response).has("password"));
        assertEquals("Test Patient", body(response).path("displayName").asString());
    }

    @Test
    void rejectsDuplicateEmail() throws Exception {
        when(accounts.existsByEmail(EMAIL)).thenReturn(true);
        var response = post("/api/v1/auth/register", REGISTER.replace(EMAIL, "PATIENT@example.test"), null);
        assertProblem(response, 409, "DUPLICATE_EMAIL");
        verify(accounts, never()).saveAndFlush(any());
    }

    @Test
    void rejectsInvalidRegistration() throws Exception {
        var response = post("/api/v1/auth/register", """
                {"email":"invalid", "password":"short", "displayName":""}
                """, null);
        assertProblem(response, 400, "INVALID_INPUT");
        verify(accounts, never()).saveAndFlush(any());
    }

    @Test
    void rejectsPasswordsOverBcryptByteLimit() throws Exception {
        var response = post("/api/v1/auth/register", REGISTER.replace(PASSWORD, "é".repeat(37)), null);
        assertProblem(response, 400, "INVALID_INPUT");
        verify(accounts, never()).saveAndFlush(any());
    }

    @Test
    void publicRegistrationCannotAssignAdminRole() throws Exception {
        var response = post("/api/v1/auth/register", REGISTER.replace("\"displayName\"", "\"role\":\"ADMIN\",\"displayName\""), null);
        assertProblem(response, 400, "INVALID_INPUT");
        verify(accounts, never()).saveAndFlush(any());
    }

    @Test
    void loginIssuesAValidScopedJwt() throws Exception {
        var account = account(Role.PATIENT);
        when(accounts.findByEmail(EMAIL)).thenReturn(Optional.of(account));

        var response = post("/api/v1/auth/login", LOGIN, null);

        assertEquals(200, response.statusCode());
        assertEquals("Bearer", body(response).path("tokenType").asString());
        assertEquals(900, body(response).path("expiresIn").asInt());
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
        var jwt = decoder.decode(body(response).path("accessToken").asString());
        assertEquals(account.getId(), jwt.getSubject());
        assertEquals("PATIENT", jwt.getClaimAsString("role"));
        assertEquals(List.of(AccessTokens.AUDIENCE), jwt.getAudience());
        assertFalse(jwt.hasClaim("email"));
    }

    @Test
    void loginRejectsInvalidCredentials() throws Exception {
        when(accounts.findByEmail(EMAIL)).thenReturn(Optional.of(account(Role.PATIENT)));
        assertProblem(post("/api/v1/auth/login", LOGIN.replace(PASSWORD, "incorrect-secret"), null),
                401, "INVALID_CREDENTIALS");
    }

    @Test
    void profileRequiresBearerTokenEvenWithSpoofedHeaders() throws Exception {
        assertProblem(get("/api/v1/patients/me", null), 401, "UNAUTHORIZED");
    }

    @Test
    void profileUsesOnlySignedSubject() throws Exception {
        var account = account(Role.PATIENT);
        when(accounts.findById(account.getId())).thenReturn(Optional.of(account));
        var patient = new Patient(account, "Test Patient");
        when(patients.findByUser_Id(account.getId())).thenReturn(Optional.of(patient));

        var response = get("/api/v1/patients/me", tokens.issue(account).accessToken());

        assertEquals(200, response.statusCode());
        assertEquals(patient.getId(), body(response).path("patientId").asString());
        assertEquals(account.getId(), body(response).path("userId").asString());
        assertFalse(body(response).has("passwordHash"));
    }

    @Test
    void missingPatientProfileReturnsNotFound() throws Exception {
        var account = account(Role.PATIENT);
        when(accounts.findById(account.getId())).thenReturn(Optional.of(account));
        assertProblem(get("/api/v1/patients/me", tokens.issue(account).accessToken()),
                404, "PROFILE_NOT_FOUND");
    }

    @Test
    void doctorCannotUsePatientProfile() throws Exception {
        assertProblem(get("/api/v1/patients/me", tokens.issue(account(Role.DOCTOR)).accessToken()), 403, "FORBIDDEN");
    }

    @Test
    void patientCannotProvisionDoctor() throws Exception {
        assertProblem(post("/api/v1/admin/doctor-accounts", DOCTOR_REQUEST,
                tokens.issue(account(Role.PATIENT)).accessToken()), 403, "FORBIDDEN");
        verify(accounts, never()).saveAndFlush(any());
    }

    @Test
    void activeAdminCanProvisionOnlyDoctorRole() throws Exception {
        var admin = account(Role.ADMIN);
        when(accounts.findById(admin.getId())).thenReturn(Optional.of(admin));
        when(accounts.saveAndFlush(any(UserAccount.class))).thenAnswer(call -> call.getArgument(0));

        var response = post("/api/v1/admin/doctor-accounts", DOCTOR_REQUEST, tokens.issue(admin).accessToken());

        assertEquals(201, response.statusCode());
        assertEquals("DOCTOR", body(response).path("role").asString());
        assertFalse(body(response).has("passwordHash"));
    }

    @Test
    void rejectsExpiredJwt() throws Exception {
        assertRejectedToken(signedToken(Instant.now().minusSeconds(1), AccessTokens.ISSUER, AccessTokens.AUDIENCE));
    }

    @Test
    void rejectsTamperedJwt() throws Exception {
        String token = tokens.issue(account(Role.PATIENT)).accessToken();
        int signatureStart = token.lastIndexOf('.') + 1;
        char replacement = token.charAt(signatureStart) == 'A' ? 'B' : 'A';
        assertRejectedToken(token.substring(0, signatureStart) + replacement + token.substring(signatureStart + 1));
    }

    @Test
    void rejectsWrongIssuerAndAudience() throws Exception {
        Instant future = Instant.now().plusSeconds(120);
        assertRejectedToken(signedToken(future, "https://wrong.example.test", AccessTokens.AUDIENCE));
        assertRejectedToken(signedToken(future, AccessTokens.ISSUER, "different-audience"));
    }

    private void assertRejectedToken(String token) throws Exception {
        assertProblem(get("/api/v1/patients/me", token), 401, "UNAUTHORIZED");
    }

    private String signedToken(Instant expiration, String issuer, String audience) {
        var claims = JwtClaimsSet.builder()
                .issuer(issuer).audience(List.of(audience)).subject(java.util.UUID.randomUUID().toString())
                .issuedAt(expiration.minusSeconds(120)).expiresAt(expiration).claim("role", "PATIENT").build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }

    private UserAccount account(Role role) {
        var account = new UserAccount(EMAIL, passwords.encode(PASSWORD), role);
        ReflectionTestUtils.setField(account, "updatedAt", LocalDateTime.parse("2026-12-13T11:00:00"));
        return account;
    }

    private void assertProblem(HttpResponse<String> response, int status, String code) {
        assertEquals(status, response.statusCode());
        assertEquals(code, body(response).path("code").asString());
        assertTrue(response.headers().firstValue("Content-Type").orElse("").startsWith("application/problem+json"));
    }

    private JsonNode body(HttpResponse<String> response) {
        return json.readTree(response.body());
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        return send(request(path, token).GET().build());
    }

    private HttpResponse<String> post(String path, String body, String token) throws Exception {
        return write("POST", path, body, token);
    }

    private HttpResponse<String> write(String method, String path, String body, String token) throws Exception {
        return send(request(path, token).header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(body)).build());
    }

    private HttpRequest.Builder request(String path, String token) {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(10))
                .header("X-User-Id", "untrusted-user")
                .header("X-Role", "ADMIN");
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return request;
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        }
    }
}
