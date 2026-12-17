package com.medislot.patient.controller;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import com.medislot.patient.exception.ApiException;
import com.medislot.patient.service.IdentityService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class DoctorIdentityController {
    private final IdentityService identities;
    private final byte[] serviceToken;

    public DoctorIdentityController(IdentityService identities,
                                    @Value("${DOCTOR_IDENTITY_TOKEN:}") String serviceToken) {
        this.identities = identities;
        this.serviceToken = serviceToken.getBytes(StandardCharsets.UTF_8);
    }

    @GetMapping("/internal/v1/accounts/doctor")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void verify(JwtAuthenticationToken doctor,
                @RequestHeader(name = "X-Doctor-Service-Token", defaultValue = "") String token) {
        if (serviceToken.length < 32 ||
                !MessageDigest.isEqual(serviceToken, token.getBytes(StandardCharsets.UTF_8))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Service authentication is required.");
        }
        identities.verifyDoctor(doctor.getToken().getSubject());
    }
}
