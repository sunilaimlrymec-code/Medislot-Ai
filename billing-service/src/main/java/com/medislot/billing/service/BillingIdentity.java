package com.medislot.billing.service;

import com.medislot.billing.client.AccountClient;
import feign.FeignException;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class BillingIdentity {
    public enum Role { PATIENT, ADMIN }
    public record Caller(Role role, String patientId) { }

    private final AccountClient accounts;

    public BillingIdentity(AccountClient accounts) {
        this.accounts = accounts;
    }

    public Caller requireActive(Jwt jwt) {
        String role = jwt.getClaimAsString("role");
        if (!"PATIENT".equals(role) && !"ADMIN".equals(role)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access is forbidden.");
        }

        try {
            var account = accounts.activeAccount("Bearer " + jwt.getTokenValue());
            if (account == null || ("PATIENT".equals(role) && account.patientId() == null)) {
                throw unavailable();
            }
            return new Caller(Role.valueOf(role), account.patientId());
        } catch (FeignException error) {
            throw switch (error.status()) {
                case 401, 403 -> new ResponseStatusException(HttpStatus.FORBIDDEN, "Access is forbidden.");
                case 404 -> new ResponseStatusException(HttpStatus.NOT_FOUND, "The required profile was not found.");
                default -> unavailable();
            };
        }
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Patient Service is temporarily unavailable.");
    }
}
