package com.medislot.patient.controller;

import com.medislot.patient.dto.AccountResponse;
import com.medislot.patient.dto.DoctorAccountRequest;
import com.medislot.patient.dto.LoginRequest;
import com.medislot.patient.dto.PatientProfile;
import com.medislot.patient.dto.RegistrationRequest;
import com.medislot.patient.dto.TokenResponse;
import com.medislot.patient.service.IdentityService;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class IdentityController {
    private final IdentityService identities;

    public IdentityController(IdentityService identities) {
        this.identities = identities;
    }

    @PostMapping("/auth/register")
    @ResponseStatus(HttpStatus.CREATED)
    PatientProfile register(@Valid @RequestBody RegistrationRequest request) {
        return identities.register(request);
    }

    @PostMapping("/auth/login")
    ResponseEntity<TokenResponse> login(@Valid @RequestBody LoginRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(identities.login(request));
    }

    @GetMapping("/patients/me")
    ResponseEntity<PatientProfile> me(JwtAuthenticationToken authentication) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(identities.myProfile(authentication.getToken()));
    }

    @PostMapping("/admin/doctor-accounts")
    @ResponseStatus(HttpStatus.CREATED)
    AccountResponse provisionDoctor(JwtAuthenticationToken authentication,
                                    @Valid @RequestBody DoctorAccountRequest request) {
        return identities.provisionDoctor(authentication.getToken().getSubject(), request);
    }
}
