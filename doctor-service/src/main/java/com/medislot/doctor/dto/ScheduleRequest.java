package com.medislot.doctor.dto;

import java.time.LocalDate;
import java.time.LocalTime;
import jakarta.validation.constraints.*;

public record ScheduleRequest(@NotNull LocalDate date, @NotNull LocalTime startTime, @NotNull LocalTime endTime,
                              @NotBlank @Size(max = 64) String timeZone,
                              @NotNull @Min(5) @Max(240) Integer slotDurationMinutes) { }
