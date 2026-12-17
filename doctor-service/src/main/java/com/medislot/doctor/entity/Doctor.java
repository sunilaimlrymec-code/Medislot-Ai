package com.medislot.doctor.entity;

import java.math.BigDecimal;
import java.util.UUID;
import com.medislot.doctor.dto.DoctorProfileRequest;
import com.medislot.doctor.dto.DoctorProfilePatch;
import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "doctors")
public class Doctor {
    @Id
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "doctor_id", length = 36)
    private String id;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "user_id", length = 36, nullable = false)
    private String userId;

    @Column(name = "full_name", length = 150, nullable = false)
    private String fullName;
    @Column(length = 100, nullable = false)
    private String specialization;
    @Column(length = 150, nullable = false)
    private String qualification;
    @Column(name = "experience_years", nullable = false)
    private short experienceYears;
    @Column(name = "consultation_fee", precision = 12, scale = 2, nullable = false)
    private BigDecimal consultationFee;
    @Column(columnDefinition = "TEXT")
    private String description;
    private boolean active = true;
    @Column(name = "schedule_revision", nullable = false)
    private long scheduleRevision;

    protected Doctor() { }

    public Doctor(String userId, DoctorProfileRequest request) {
        id = UUID.randomUUID().toString();
        this.userId = userId;
        updateProfile(request);
    }

    private void updateProfile(DoctorProfileRequest request) {
        fullName = request.fullName().strip();
        specialization = request.specialization().strip();
        qualification = request.qualification().strip();
        experienceYears = request.experienceYears().shortValue();
        consultationFee = request.consultationFee();
        description = request.description() == null ? null : request.description().strip();
    }

    public void patch(DoctorProfilePatch request) {
        if (request.fullName() != null) { fullName = request.fullName().strip(); }
        if (request.specialization() != null) { specialization = request.specialization().strip(); }
        if (request.qualification() != null) { qualification = request.qualification().strip(); }
        if (request.experienceYears() != null) { experienceYears = request.experienceYears().shortValue(); }
        if (request.consultationFee() != null) { consultationFee = request.consultationFee(); }
        if (request.description() != null) { description = request.description().strip(); }
    }

    public String getId() { return id; }
    public String getUserId() { return userId; }
    public String getFullName() { return fullName; }
    public String getSpecialization() { return specialization; }
    public String getQualification() { return qualification; }
    public short getExperienceYears() { return experienceYears; }
    public BigDecimal getConsultationFee() { return consultationFee; }
    public String getDescription() { return description; }
    public boolean isActive() { return active; }
    public long getScheduleRevision() { return scheduleRevision; }
    public void recordScheduleDecision(long revision) { scheduleRevision = revision; }
}
