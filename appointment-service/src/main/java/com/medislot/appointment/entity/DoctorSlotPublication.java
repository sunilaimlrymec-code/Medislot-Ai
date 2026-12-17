package com.medislot.appointment.entity;

import com.medislot.appointment.dto.SchedulePublication;
import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "doctor_slot_publications")
public class DoctorSlotPublication {
    @Id
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "doctor_id", length = 36)
    private String doctorId;
    private long revision;
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "command_id", length = 36)
    private String commandId;
    private boolean accepted;

    protected DoctorSlotPublication() { }

    public DoctorSlotPublication(String doctorId) { this.doctorId = doctorId; }

    public long getRevision() { return revision; }
    public String getCommandId() { return commandId; }

    public SchedulePublication.Decision decision() {
        return new SchedulePublication.Decision(commandId, revision, accepted);
    }

    public SchedulePublication.Decision record(SchedulePublication command, boolean accepted) {
        this.revision = command.revision();
        this.commandId = command.commandId().toString();
        this.accepted = accepted;
        return decision();
    }
}
