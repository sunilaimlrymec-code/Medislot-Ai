package com.medislot.patient.service;

import java.util.Locale;
import java.util.Optional;

import com.medislot.patient.dto.AdminPatient;
import com.medislot.patient.entity.Patient;
import com.medislot.patient.entity.Role;
import com.medislot.patient.exception.ApiException;
import com.medislot.patient.repository.PatientRepository;
import com.medislot.patient.repository.UserAccountRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminPatients {
    private final PatientRepository patients;
    private final UserAccountRepository accounts;
    private final IdentityService identities;

    public AdminPatients(PatientRepository patients, UserAccountRepository accounts, IdentityService identities) {
        this.patients = patients;
        this.accounts = accounts;
        this.identities = identities;
    }

    @Transactional(readOnly = true)
    public AdminPatient.Page list(String adminId, String search, String status, int page, int size) {
        identities.requireActiveRole(adminId, Role.ADMIN);
        if (search.length() > 254 || page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Search or pagination is invalid.");
        }
        Boolean active = switch (status) {
            case "ALL" -> null;
            case "ACTIVE" -> true;
            case "INACTIVE" -> false;
            default -> throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Unknown account status.");
        };
        var results = patients.findDirectory(search.strip().toLowerCase(Locale.ROOT), active,
                PageRequest.of(page, size, Sort.by("fullName", "id")));
        return new AdminPatient.Page(results.map(AdminPatients::details).getContent(), page, size,
                results.getTotalElements(), results.getTotalPages());
    }

    @Transactional(readOnly = true)
    public AdminPatient view(String adminId, String id) {
        identities.requireActiveRole(adminId, Role.ADMIN);
        return details(requirePatient(patients.findDirectoryPatient(id)));
    }

    @Transactional
    public AdminPatient update(String adminId, String id, AdminPatient.Update request) {
        identities.requireActiveRole(adminId, Role.ADMIN);
        requireConfirmation(request.confirmed());
        var patient = requirePatient(patients.lockDirectoryPatient(id));
        var account = patient.getUser();
        String email = IdentityService.normalizeEmail(request.email());
        if (!email.equals(account.getEmail()) && accounts.existsByEmailAndIdNot(email, account.getId())) {
            throw IdentityService.duplicateEmail();
        }
        String phone = request.phone();
        patient.updateDetails(request.displayName().strip(), phone == null || phone.isBlank() ? null : phone.strip(),
                request.dateOfBirth());
        account.updateEmail(email);
        try {
            patients.flush();
        } catch (DataIntegrityViolationException exception) {
            throw IdentityService.emailWriteFailure(exception);
        }
        return details(patient);
    }

    @Transactional
    public AdminPatient changeStatus(String adminId, String id, AdminPatient.StatusChange request) {
        identities.requireActiveRole(adminId, Role.ADMIN);
        requireConfirmation(request.confirmed());
        var patient = requirePatient(patients.lockDirectoryPatient(id));
        patient.getUser().changeActive(request.active());
        return details(patient);
    }

    private static void requireConfirmation(Boolean confirmed) {
        if (!Boolean.TRUE.equals(confirmed)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "CONFIRMATION_REQUIRED", "Confirm the requested change.");
        }
    }

    private static Patient requirePatient(Optional<Patient> patient) {
        return patient.orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "PATIENT_NOT_FOUND", "Patient was not found."));
    }

    private static AdminPatient details(Patient patient) {
        var account = patient.getUser();
        return new AdminPatient(patient.getId(), patient.getFullName(), account.getEmail(), patient.getPhone(),
                patient.getDateOfBirth(), account.isActive());
    }
}
