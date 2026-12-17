package com.medislot.appointment.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "appointments")
public class Appointment {
    public enum Status { CONFIRMED, CANCELLED, COMPLETED }

    @Id
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "appointment_id", length = 36)
    private String id;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "patient_id", length = 36, nullable = false)
    private String patientId;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "doctor_id", length = 36, nullable = false)
    private String doctorId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "slot_id", nullable = false)
    private AppointmentSlot slot;

    @Column(name = "consultation_fee", precision = 12, scale = 2, nullable = false)
    private BigDecimal fee;

    @Enumerated(EnumType.STRING)
    @Column(name = "appointment_status", nullable = false)
    private Status status;

    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    @Column(name = "booked_at", nullable = false)
    private LocalDateTime bookedAt;

    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    @Column(name = "cancelled_at")
    private LocalDateTime cancelledAt;

    protected Appointment() { }

    public Appointment(String patientId, AppointmentSlot slot, BigDecimal fee, LocalDateTime now) {
        id = UUID.randomUUID().toString();
        this.patientId = patientId;
        doctorId = slot.getDoctorId();
        this.slot = slot;
        this.fee = fee;
        status = Status.CONFIRMED;
        bookedAt = now;
    }

    public String getId() { return id; }
    public String getPatientId() { return patientId; }
    public String getDoctorId() { return doctorId; }
    public AppointmentSlot getSlot() { return slot; }
    public BigDecimal getFee() { return fee; }
    public Status getStatus() { return status; }

    public void cancel(LocalDateTime now) {
        status = Status.CANCELLED;
        cancelledAt = now;
    }

    public void moveTo(AppointmentSlot destination) { slot = destination; }

    public void complete() { status = Status.COMPLETED; }
}
