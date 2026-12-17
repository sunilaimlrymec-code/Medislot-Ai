package com.medislot.appointment.dto;

import java.time.Instant;
import java.util.UUID;
import jakarta.validation.constraints.*;

public record SchedulePublication(@NotNull UUID commandId, @NotNull UUID scheduleId, @Positive long revision,
                                  @NotNull Instant startsAt, @NotNull Instant endsAt,
                                  int slotDurationMinutes, @NotNull Boolean active) {
    public record Decision(String commandId, long revision, boolean accepted) { }
}
