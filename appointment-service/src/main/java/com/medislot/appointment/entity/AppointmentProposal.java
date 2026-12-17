package com.medislot.appointment.entity;

import java.time.LocalDateTime;

import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "appointment_proposals")
public class AppointmentProposal {
    public enum Operation { BOOK, CANCEL, RESCHEDULE }

    @Id
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "proposal_id", length = 36)
    private String id;
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(nullable = false, length = 36)
    private String userId;
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(nullable = false, length = 36)
    private String patientId;
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 12)
    private Operation operation;
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(length = 36)
    private String appointmentId;
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(length = 36)
    private String originalSlotId;
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(length = 36)
    private String destinationSlotId;
    private Long destinationVersion;
    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    @Column(nullable = false)
    private LocalDateTime expiresAt;
    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    private LocalDateTime consumedAt;

    protected AppointmentProposal() { }

    public AppointmentProposal(String id, String userId, String patientId, Operation operation,
            String appointmentId, String originalSlotId, String destinationSlotId, Long destinationVersion,
            LocalDateTime expiresAt) {
        this.id = id;
        this.userId = userId;
        this.patientId = patientId;
        this.operation = operation;
        this.appointmentId = appointmentId;
        this.originalSlotId = originalSlotId;
        this.destinationSlotId = destinationSlotId;
        this.destinationVersion = destinationVersion;
        this.expiresAt = expiresAt;
    }

    public String getId() { return id; }
    public String getUserId() { return userId; }
    public String getPatientId() { return patientId; }
    public Operation getOperation() { return operation; }
    public String getAppointmentId() { return appointmentId; }
    public String getOriginalSlotId() { return originalSlotId; }
    public String getDestinationSlotId() { return destinationSlotId; }
    public Long getDestinationVersion() { return destinationVersion; }
    public LocalDateTime getExpiresAt() { return expiresAt; }
    public LocalDateTime getConsumedAt() { return consumedAt; }

    public void consume(LocalDateTime time) { consumedAt = time; }
}
