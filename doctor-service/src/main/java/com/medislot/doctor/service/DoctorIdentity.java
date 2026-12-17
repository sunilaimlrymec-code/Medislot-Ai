package com.medislot.doctor.service;

import com.medislot.doctor.client.PatientIdentityClient;
import com.medislot.doctor.exception.DoctorException;
import feign.FeignException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;

@Service
public class DoctorIdentity {
    private final PatientIdentityClient patient;
    private final String serviceToken;

    public DoctorIdentity(PatientIdentityClient patient, @Value("${DOCTOR_IDENTITY_TOKEN:}") String serviceToken) {
        this.patient = patient;
        this.serviceToken = serviceToken;
    }

    public String requireActive(Jwt jwt) {
        if (!"DOCTOR".equals(jwt.getClaimAsString("role"))) {
            throw DoctorException.forbidden();
        }
        if (serviceToken.length() < 32) {
            throw unavailable();
        }
        try {
            patient.verify("Bearer " + jwt.getTokenValue(), serviceToken);
        } catch (FeignException error) {
            if (error.status() == 401 || error.status() == 403) {
                throw DoctorException.forbidden();
            }
            throw unavailable();
        }
        return jwt.getSubject();
    }

    private DoctorException unavailable() {
        return new DoctorException(HttpStatus.SERVICE_UNAVAILABLE, "IDENTITY_UNAVAILABLE",
                "Doctor identity verification is temporarily unavailable.");
    }
}
