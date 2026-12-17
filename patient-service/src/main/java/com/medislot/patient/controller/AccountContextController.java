package com.medislot.patient.controller;

import com.medislot.patient.service.IdentityService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AccountContextController {
    private final IdentityService identities;

    public AccountContextController(IdentityService identities) {
        this.identities = identities;
    }

    @GetMapping("/internal/v1/accounts/me")
    ResponseEntity<IdentityService.AccountContext> activeAccount(@AuthenticationPrincipal Jwt jwt) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(identities.activeContext(jwt));
    }
}
