package com.medislot.patient.dto;

import com.medislot.patient.entity.Role;

public record PatientProfile(String patientId, String userId, String email, Role role, String displayName) {
}
