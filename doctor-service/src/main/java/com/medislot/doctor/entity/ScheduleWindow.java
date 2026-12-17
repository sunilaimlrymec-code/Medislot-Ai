package com.medislot.doctor.entity;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Embeddable
public class ScheduleWindow {
    @Column(name = "schedule_date", nullable = false)
    private LocalDate date;
    // Use JDBC wall-clock types directly, without a java.sql.Time or Timestamp conversion.
    @JdbcTypeCode(SqlTypes.LOCAL_TIME)
    @Column(name = "start_time", nullable = false)
    private LocalTime startTime;
    @JdbcTypeCode(SqlTypes.LOCAL_TIME)
    @Column(name = "end_time", nullable = false)
    private LocalTime endTime;
    @Column(name = "time_zone", length = 64, nullable = false)
    private String timeZone;
    @Column(name = "slot_duration_minutes", nullable = false)
    private short duration;
    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    @Column(name = "starts_at", nullable = false)
    private LocalDateTime startsAt;
    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    @Column(name = "ends_at", nullable = false)
    private LocalDateTime endsAt;
    @Column(nullable = false)
    private boolean active;

    protected ScheduleWindow() { }

    public ScheduleWindow(LocalDate date, LocalTime startTime, LocalTime endTime, String timeZone, int duration,
                          LocalDateTime startsAt, LocalDateTime endsAt, boolean active) {
        this.date = date;
        this.startTime = startTime;
        this.endTime = endTime;
        this.timeZone = timeZone;
        this.duration = (short) duration;
        this.startsAt = startsAt;
        this.endsAt = endsAt;
        this.active = active;
    }

    public ScheduleWindow deactivate() {
        return new ScheduleWindow(date, startTime, endTime, timeZone, duration, startsAt, endsAt, false);
    }

    public LocalDate getDate() { return date; }
    public LocalTime getStartTime() { return startTime; }
    public LocalTime getEndTime() { return endTime; }
    public String getTimeZone() { return timeZone; }
    public int getDuration() { return duration; }
    public LocalDateTime getStartsAt() { return startsAt; }
    public LocalDateTime getEndsAt() { return endsAt; }
    public boolean isActive() { return active; }
}
