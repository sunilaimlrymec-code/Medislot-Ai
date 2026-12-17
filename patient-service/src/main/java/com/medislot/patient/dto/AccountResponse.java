package com.medislot.patient.dto;

import com.medislot.patient.entity.Role;

public record AccountResponse(String userId, String email, Role role) {
}
