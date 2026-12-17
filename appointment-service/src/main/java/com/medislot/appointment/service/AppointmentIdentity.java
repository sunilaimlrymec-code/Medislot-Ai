package com.medislot.appointment.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.function.Supplier;

import com.medislot.appointment.client.AccountClient;
import com.medislot.appointment.client.DoctorClient;
import feign.FeignException;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AppointmentIdentity {
    public enum Role { PATIENT, DOCTOR, ADMIN }
    public record Caller(String userId, Role role, String profileId, String bearer) {
        // Keep the bearer out of accidental record logging.
        @Override
        public String toString() { return "Caller[role=" + role + "]"; }
    }

    private final AccountClient accounts;
    private final DoctorClient doctors;

    public AppointmentIdentity(AccountClient accounts, DoctorClient doctors) {
        this.accounts = accounts;
        this.doctors = doctors;
    }

    public Caller requireActive(Jwt jwt, boolean doctorProfileRequired) {
        String bearer = "Bearer " + jwt.getTokenValue();
        Role role = Role.valueOf(jwt.getClaimAsString("role"));
        var account = lookup(() -> accounts.activeAccount(bearer));
        String profileId = switch (role) {
            case PATIENT -> account.patientId();
            case DOCTOR -> doctorProfileRequired ? lookup(() -> doctors.ownProfile(bearer)).doctorId() : null;
            case ADMIN -> null;
        };
        if ((role == Role.PATIENT || (role == Role.DOCTOR && doctorProfileRequired)) && profileId == null) {
            throw unavailable();
        }
        return new Caller(jwt.getSubject(), role, profileId, bearer);
    }

    public BigDecimal fee(String doctorId, Caller caller) {
        var profile = lookup(() -> doctors.fee(doctorId, caller.bearer()));
        if (!"INR".equals(profile.currency()) || profile.consultationFee() == null) {
            throw unavailable();
        }
        try {
            var fee = new BigDecimal(profile.consultationFee()).setScale(2, RoundingMode.UNNECESSARY);
            if (fee.signum() >= 0 && fee.precision() <= 12) {
                return fee;
            }
        } catch (NumberFormatException | ArithmeticException error) {
            throw unavailable();
        }
        throw unavailable();
    }

    private <T> T lookup(Supplier<T> request) {
        try {
            T result = request.get();
            if (result == null) {
                throw unavailable();
            }
            return result;
        } catch (FeignException error) {
            throw switch (error.status()) {
                case 401, 403 -> new ResponseStatusException(HttpStatus.FORBIDDEN, "Access is forbidden.");
                case 404 -> new ResponseStatusException(HttpStatus.NOT_FOUND, "The required profile was not found.");
                default -> unavailable();
            };
        }
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "A required service is temporarily unavailable.");
    }
}
