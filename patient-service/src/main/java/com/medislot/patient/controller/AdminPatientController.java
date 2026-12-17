package com.medislot.patient.controller;

import java.util.UUID;

import com.medislot.patient.dto.AdminPatient;
import com.medislot.patient.service.AdminPatients;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/patients")
public class AdminPatientController {
    private final AdminPatients patients;

    public AdminPatientController(AdminPatients patients) {
        this.patients = patients;
    }

    @GetMapping
    ResponseEntity<AdminPatient.Page> list(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(defaultValue = "") String search, @RequestParam(defaultValue = "ALL") String status,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return privateResponse(patients.list(jwt.getSubject(), search, status, page, size));
    }

    @GetMapping("/{id}")
    ResponseEntity<AdminPatient> view(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return privateResponse(patients.view(jwt.getSubject(), id.toString()));
    }

    @PutMapping("/{id}")
    ResponseEntity<AdminPatient> update(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
            @Valid @RequestBody AdminPatient.Update request) {
        return privateResponse(patients.update(jwt.getSubject(), id.toString(), request));
    }

    @PatchMapping("/{id}/status")
    ResponseEntity<AdminPatient> changeStatus(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
            @Valid @RequestBody AdminPatient.StatusChange request) {
        return privateResponse(patients.changeStatus(jwt.getSubject(), id.toString(), request));
    }

    private static <T> ResponseEntity<T> privateResponse(T data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(data);
    }
}
