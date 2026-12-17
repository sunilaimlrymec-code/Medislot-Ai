package com.medislot.doctor.service;

import java.time.*;
import java.util.Set;
import com.medislot.doctor.dto.ScheduleRequest;
import com.medislot.doctor.entity.ScheduleWindow;
import com.medislot.doctor.exception.DoctorException;

final class ScheduleRules {
    private static final Set<String> TIME_ZONES = ZoneId.getAvailableZoneIds();

    private ScheduleRules() { }

    static ScheduleWindow resolve(ScheduleRequest request) {
        if (!"UTC".equals(request.timeZone()) && !TIME_ZONES.contains(request.timeZone())) {
            throw DoctorException.invalid("Use UTC or an IANA time zone.");
        }
        int minutes = request.slotDurationMinutes();
        var start = request.date().atTime(request.startTime());
        var end = request.date().atTime(request.endTime());
        long length = Duration.between(start, end).toMinutes();
        if (request.date().getYear() < 1001 || request.date().getYear() > 9998
                || length < minutes || length % minutes != 0
                || start.toLocalTime().toSecondOfDay() % (minutes * 60) != 0
                || end.toLocalTime().toSecondOfDay() % (minutes * 60) != 0
                || start.getNano() != 0 || end.getNano() != 0) {
            throw DoctorException.invalid("Use a same-day window aligned to whole slots.");
        }
        var rules = ZoneId.of(request.timeZone()).getRules();
        var starts = rules.getValidOffsets(start);
        var ends = rules.getValidOffsets(end);
        if (starts.size() != 1 || ends.size() != 1 || !starts.getFirst().equals(ends.getFirst())) {
            throw DoctorException.invalid("Schedule windows cannot cross daylight-saving transitions.");
        }
        return new ScheduleWindow(request.date(), request.startTime(), request.endTime(), request.timeZone(), minutes,
                LocalDateTime.ofInstant(start.toInstant(starts.getFirst()), ZoneOffset.UTC),
                LocalDateTime.ofInstant(end.toInstant(ends.getFirst()), ZoneOffset.UTC), true);
    }
}
