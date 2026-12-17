package com.medislot.doctor.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "doctor_schedules")
public class DoctorSchedule {
    @Id
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "schedule_id", length = 36)
    private String id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "doctor_id", nullable = false)
    private Doctor doctor;

    @Embedded
    private ScheduleWindow window;

    protected DoctorSchedule() { }

    public DoctorSchedule(String id, Doctor doctor, ScheduleWindow window) {
        this.id = id;
        this.doctor = doctor;
        this.window = window;
    }

    public String getId() { return id; }
    public String getDoctorId() { return doctor.getId(); }
    public ScheduleWindow getWindow() { return window; }
    public void replace(ScheduleWindow next) { window = next; }
}
