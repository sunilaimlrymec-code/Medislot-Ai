package com.medislot.patient.service;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;

import com.medislot.patient.dto.AccountResponse;
import com.medislot.patient.dto.DoctorAccountRequest;
import com.medislot.patient.dto.LoginRequest;
import com.medislot.patient.dto.PatientProfile;
import com.medislot.patient.dto.RegistrationRequest;
import com.medislot.patient.dto.TokenResponse;
import com.medislot.patient.entity.Patient;
import com.medislot.patient.entity.Role;
import com.medislot.patient.entity.UserAccount;
import com.medislot.patient.exception.ApiException;
import com.medislot.patient.repository.PatientRepository;
import com.medislot.patient.repository.UserAccountRepository;
import com.medislot.patient.security.AccessTokens;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class IdentityService {
    private final UserAccountRepository accounts;
    private final PatientRepository patients;
    private final PasswordEncoder passwords;
    private final AccessTokens tokens;
    private final String unknownAccountHash;

    public IdentityService(UserAccountRepository accounts, PatientRepository patients,
                           PasswordEncoder passwords, AccessTokens tokens) {
        this.accounts = accounts;
        this.patients = patients;
        this.passwords = passwords;
        this.tokens = tokens;
        this.unknownAccountHash = passwords.encode(UUID.randomUUID().toString());
    }

    @Transactional
    public PatientProfile register(RegistrationRequest request) {
        UserAccount account = createAccount(request.email(), request.password(), Role.PATIENT);
        return profile(patients.save(new Patient(account, request.displayName().strip())), account);
    }

    @Transactional(readOnly = true)
    public TokenResponse login(LoginRequest request) {
        String email = normalizeEmail(request.email());
        String password = bcryptInput(request.password());
        UserAccount account = accounts.findByEmail(email).orElse(null);
        String hash = account == null ? unknownAccountHash : account.getPasswordHash();
        if (!passwords.matches(password, hash) || account == null || !account.isActive()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Email or password is incorrect.");
        }
        return tokens.issue(account);
    }

    @Transactional(readOnly = true)
    public PatientProfile myProfile(Jwt jwt) {
        UserAccount account = requirePatientSession(jwt);
        Patient patient = patients.findByUser_Id(account.getId()).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "PROFILE_NOT_FOUND", "Patient profile was not found."));
        return profile(patient, account);
    }

    public record AccountContext(String patientId) { }

    @Transactional(readOnly = true)
    public AccountContext activeContext(Jwt jwt) {
        var role = Role.valueOf(jwt.getClaimAsString("role"));
        if (role != Role.PATIENT) {
            requireActiveRole(jwt.getSubject(), role);
            return new AccountContext(null);
        }
        var account = requirePatientSession(jwt);
        return new AccountContext(patients.findByUser_Id(account.getId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "PROFILE_NOT_FOUND",
                        "Patient profile was not found.")).getId());
    }

    @Transactional(readOnly = true)
    public void verifyDoctor(String userId) {
        requireActiveRole(userId, Role.DOCTOR);
    }

    @Transactional
    public AccountResponse provisionDoctor(String adminId, DoctorAccountRequest request) {
        requireActiveRole(adminId, Role.ADMIN);
        UserAccount account = createAccount(request.email(), request.password(), Role.DOCTOR);
        return new AccountResponse(account.getId(), account.getEmail(), account.getRole());
    }

    private UserAccount createAccount(String loginEmail, String password, Role role) {
        String email = normalizeEmail(loginEmail);
        bcryptInput(password);
        if (accounts.existsByEmail(email)) {
            throw duplicateEmail();
        }
        try {
            return accounts.saveAndFlush(new UserAccount(email, passwords.encode(password), role));
        } catch (DataIntegrityViolationException exception) {
            // The database resolves races between two registrations for the same email.
            throw emailWriteFailure(exception);
        }
    }

    UserAccount requireActiveRole(String userId, Role role) {
        return accounts.findById(userId)
                .filter(account -> account.isActive() && account.getRole() == role)
                .orElseThrow(() -> new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Access is forbidden."));
    }

    private UserAccount requirePatientSession(Jwt jwt) {
        return accounts.findById(jwt.getSubject()).filter(account -> account.getRole() == Role.PATIENT
                        && account.isActive() && account.getSessionRevision() != null
                        && account.getSessionRevision().equals(jwt.getClaimAsString(AccessTokens.PATIENT_REVISION)))
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Sign in again."));
    }

    private PatientProfile profile(Patient patient, UserAccount account) {
        return new PatientProfile(patient.getId(), account.getId(), account.getEmail(), account.getRole(),
                patient.getFullName());
    }

    static String normalizeEmail(String email) {
        String normalized = email.strip().toLowerCase(Locale.ROOT);
        if (normalized.length() > 254) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Email is too long.");
        }
        return normalized;
    }

    static String bcryptInput(String password) {
        if (password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Password exceeds 72 UTF-8 bytes.");
        }
        return password;
    }

    static RuntimeException emailWriteFailure(DataIntegrityViolationException exception) {
        if (exception.getCause() instanceof ConstraintViolationException constraint) {
            String name = constraint.getConstraintName();
            if ("uq_users_email".equals(name) || "users.uq_users_email".equals(name)) { return duplicateEmail(); }
        }
        return exception;
    }

    static ApiException duplicateEmail() {
        return new ApiException(HttpStatus.CONFLICT, "DUPLICATE_EMAIL", "An account with that email already exists.");
    }
}
