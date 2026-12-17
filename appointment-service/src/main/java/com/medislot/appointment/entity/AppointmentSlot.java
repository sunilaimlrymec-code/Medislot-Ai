package com.medislot.appointment.entity;

import java.time.LocalDateTime;
import java.util.UUID;
import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "appointment_slots")
public class AppointmentSlot {
    public enum Status { AVAILABLE, BOOKED, BLOCKED }

    @Id
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "slot_id", length = 36)
    private String id;
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "doctor_id", length = 36, nullable = false)
    private String doctorId;
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "source_schedule_id", length = 36, nullable = false)
    private String sourceScheduleId;
    // These DATETIME values already represent UTC clock fields.
    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    @Column(name = "start_at", nullable = false)
    private LocalDateTime start;
    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    @Column(name = "end_at", nullable = false)
    private LocalDateTime end;
    @Enumerated(EnumType.STRING)
    @Column(name = "slot_status", nullable = false)
    private Status status;
    @Column(name = "schedule_retired", nullable = false)
    private boolean retired;
    @Version
    private long version;

    protected AppointmentSlot() { }

    public AppointmentSlot(String doctorId, String scheduleId, LocalDateTime start, LocalDateTime end) {
        id = UUID.randomUUID().toString();
        this.doctorId = doctorId;
        this.start = start;
        activate(scheduleId, end);
    }

    public String getDoctorId() { return doctorId; }

    public void reserve() { status = Status.BOOKED; }

    public void release() { status = retired ? Status.BLOCKED : Status.AVAILABLE; }

    public String getId() { return id; }
    public String getSourceScheduleId() { return sourceScheduleId; }
    public LocalDateTime getStart() { return start; }
    public LocalDateTime getEnd() { return end; }
    public Status getStatus() { return status; }
    public long getVersion() { return version; }
    public boolean isRetired() { return retired; }

    public void activate(String scheduleId, LocalDateTime end) {
        sourceScheduleId = scheduleId;
        this.end = end;
        status = Status.AVAILABLE;
        retired = false;
    }

    public void retire() {
        if (status == Status.AVAILABLE) {
            status = Status.BLOCKED;
            retired = true;
        }
    }
}
