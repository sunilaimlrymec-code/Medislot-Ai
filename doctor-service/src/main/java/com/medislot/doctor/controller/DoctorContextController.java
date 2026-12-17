package com.medislot.doctor.controller;

import com.medislot.doctor.service.DoctorIdentity;
import com.medislot.doctor.service.DoctorProfiles;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class DoctorContextController {
    public record DoctorContext(String doctorId) { }

    private final DoctorIdentity identity;
    private final DoctorProfiles profiles;

    public DoctorContextController(DoctorIdentity identity, DoctorProfiles profiles) {
        this.identity = identity;
        this.profiles = profiles;
    }

    @GetMapping("/internal/v1/doctors/me")
    DoctorContext ownProfile(@AuthenticationPrincipal Jwt jwt) {
        return new DoctorContext(profiles.ownProfile(identity.requireActive(jwt)).doctorId());
    }
}
