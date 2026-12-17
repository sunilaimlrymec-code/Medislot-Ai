package com.medislot.appointment.controller;

import java.time.Instant;
import java.util.UUID;

import com.medislot.appointment.dto.*;
import com.medislot.appointment.service.AppointmentIdentity;
import com.medislot.appointment.service.Appointments;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class AppointmentController {
    private static final String KEY_PATTERN = "[!-~]{1,128}";

    private final Appointments appointments;
    private final AppointmentIdentity identity;

    public AppointmentController(Appointments appointments, AppointmentIdentity identity) {
        this.appointments = appointments;
        this.identity = identity;
    }

    @GetMapping("/slots")
    PageView<SlotView> available(@AuthenticationPrincipal Jwt jwt, @RequestParam UUID doctorId,
            @RequestParam Instant from, @RequestParam Instant to,
            @RequestParam(defaultValue = "0") @Min(0) @Max(10000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        identity.requireActive(jwt, false);
        return appointments.available(doctorId.toString(), from, to, page, size);
    }

    @PostMapping("/appointments")
    @ResponseStatus(HttpStatus.CREATED)
    AppointmentView book(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody SlotRequest body,
            @RequestHeader("Idempotency-Key") @Pattern(regexp = KEY_PATTERN) String key) {
        return appointments.book(identity.requireActive(jwt, false), body.slotId().toString(), key);
    }

    @GetMapping("/appointments")
    PageView<AppointmentView> list(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(defaultValue = "0") @Min(0) @Max(10000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return appointments.list(identity.requireActive(jwt, true), page, size);
    }

    @PostMapping("/appointments/{id}/cancel")
    AppointmentView cancel(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return appointments.cancel(identity.requireActive(jwt, false), id.toString());
    }

    @PostMapping("/appointments/{id}/reschedule")
    AppointmentView reschedule(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
            @Valid @RequestBody SlotRequest body,
            @RequestHeader("Idempotency-Key") @Pattern(regexp = KEY_PATTERN) String key) {
        return appointments.reschedule(identity.requireActive(jwt, false), id.toString(), body.slotId().toString(), key);
    }

    @PostMapping("/appointments/{id}/complete")
    AppointmentView complete(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return appointments.complete(identity.requireActive(jwt, true), id.toString());
    }
}
