package com.medislot.doctor.controller;

import java.util.List;
import java.util.UUID;
import com.medislot.doctor.dto.*;
import com.medislot.doctor.service.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/doctors")
public class DoctorController {
    private final DoctorIdentity identity;
    private final DoctorProfiles profiles;
    private final DoctorSchedules schedules;

    public DoctorController(DoctorIdentity identity, DoctorProfiles profiles, DoctorSchedules schedules) {
        this.identity = identity;
        this.profiles = profiles;
        this.schedules = schedules;
    }

    @GetMapping
    DoctorPage search(@RequestParam(required = false) @Size(max = 100) String specialization,
                      @RequestParam(defaultValue = "0") @Min(0) @Max(10000) int page,
                      @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return profiles.search(specialization, page, size);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    DoctorProfile create(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody DoctorProfileRequest request) {
        return profiles.create(identity.requireActive(jwt), request);
    }

    @GetMapping("/{doctorId}")
    DoctorProfile get(@PathVariable UUID doctorId) {
        return profiles.get(doctorId.toString());
    }

    @GetMapping("/me")
    DoctorProfile me(@AuthenticationPrincipal Jwt jwt) {
        return profiles.ownProfile(identity.requireActive(jwt));
    }

    @PatchMapping("/{doctorId}")
    DoctorProfile update(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID doctorId,
                         @Valid @RequestBody DoctorProfilePatch request) {
        return profiles.update(doctorId.toString(), identity.requireActive(jwt), request);
    }

    @GetMapping("/{doctorId}/schedule")
    List<ScheduleView> schedules(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID doctorId) {
        return schedules.list(doctorId.toString(), identity.requireActive(jwt));
    }

    @PostMapping("/{doctorId}/schedule")
    ResponseEntity<ScheduleChange> createSchedule(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID doctorId,
                                                  @Valid @RequestBody ScheduleRequest request) {
        return response(schedules.save(doctorId.toString(), identity.requireActive(jwt), null, request),
                HttpStatus.CREATED);
    }

    @PutMapping("/{doctorId}/schedule/{scheduleId}")
    ResponseEntity<ScheduleChange> updateSchedule(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID doctorId,
            @PathVariable UUID scheduleId, @Valid @RequestBody ScheduleRequest request) {
        return response(schedules.save(doctorId.toString(), identity.requireActive(jwt), scheduleId.toString(), request),
                HttpStatus.OK);
    }

    @DeleteMapping("/{doctorId}/schedule/{scheduleId}")
    ResponseEntity<ScheduleChange> deactivate(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID doctorId,
                                               @PathVariable UUID scheduleId) {
        return response(schedules.deactivate(doctorId.toString(), identity.requireActive(jwt), scheduleId.toString()),
                HttpStatus.OK);
    }

    @PostMapping("/{doctorId}/schedule/publication")
    ResponseEntity<ScheduleChange> retry(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID doctorId,
                                         @RequestParam(required = false) UUID expectedCommandId) {
        return response(schedules.retry(doctorId.toString(), identity.requireActive(jwt), expectedCommandId), HttpStatus.OK);
    }

    private ResponseEntity<ScheduleChange> response(ScheduleChange change, HttpStatus publishedStatus) {
        return ResponseEntity.status("PENDING".equals(change.publicationStatus()) ? HttpStatus.ACCEPTED : publishedStatus)
                .body(change);
    }
}
