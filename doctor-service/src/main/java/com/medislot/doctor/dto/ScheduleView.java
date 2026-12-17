package com.medislot.doctor.dto;

import java.time.*;
import com.medislot.doctor.entity.DoctorSchedule;

public record ScheduleView(String scheduleId, LocalDate date, LocalTime startTime, LocalTime endTime,
                           String timeZone, int slotDurationMinutes, Instant startsAt, Instant endsAt,
                           boolean active) {
    public static ScheduleView from(DoctorSchedule schedule) {
        var window = schedule.getWindow();
        return new ScheduleView(schedule.getId(), window.getDate(), window.getStartTime(), window.getEndTime(),
                window.getTimeZone(), window.getDuration(), window.getStartsAt().toInstant(ZoneOffset.UTC),
                window.getEndsAt().toInstant(ZoneOffset.UTC), window.isActive());
    }
}
