package com.medislot.doctor.entity;

import java.time.ZoneOffset;
import java.util.UUID;
import com.medislot.doctor.dto.Publication;
import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "pending_schedule_changes")
public class PendingScheduleChange {
    @Id
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "doctor_id", length = 36)
    private String doctorId;
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "command_id", length = 36)
    private String commandId;
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "schedule_id", length = 36, nullable = false)
    private String scheduleId;
    @Embedded
    private ScheduleWindow window;

    protected PendingScheduleChange() { }

    public PendingScheduleChange(String doctorId) {
        this.doctorId = doctorId;
    }

    public void stage(String scheduleId, ScheduleWindow window) {
        commandId = UUID.randomUUID().toString();
        this.scheduleId = scheduleId;
        this.window = window;
    }

    public Publication publication(long revision) {
        return new Publication(commandId, scheduleId, revision, window.getStartsAt().toInstant(ZoneOffset.UTC),
                window.getEndsAt().toInstant(ZoneOffset.UTC), window.getDuration(), window.isActive());
    }

    public String getCommandId() { return commandId; }
    public String getScheduleId() { return scheduleId; }
    public ScheduleWindow getWindow() { return window; }
    public boolean isPending() { return commandId != null; }
    public void finish() { commandId = null; }
}
