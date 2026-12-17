package com.medislot.doctor.dto;

import java.time.Instant;

public record Publication(String commandId, String scheduleId, long revision, Instant startsAt, Instant endsAt,
                          int slotDurationMinutes, boolean active) {
    public record Decision(String commandId, long revision, Boolean accepted) { }
}
