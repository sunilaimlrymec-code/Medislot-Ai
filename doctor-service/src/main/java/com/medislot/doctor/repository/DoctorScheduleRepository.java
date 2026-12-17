package com.medislot.doctor.repository;

import java.time.LocalDateTime;
import java.util.List;
import com.medislot.doctor.entity.DoctorSchedule;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;

public interface DoctorScheduleRepository extends JpaRepository<DoctorSchedule, String> {
    @Query("select s from DoctorSchedule s where s.doctor.id = :doctorId order by s.window.startsAt, s.id")
    List<DoctorSchedule> listForDoctor(String doctorId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select s from DoctorSchedule s where s.doctor.id = :doctorId and s.id <> :scheduleId
            and s.window.active = true and s.window.startsAt < :endsAt and s.window.endsAt > :startsAt
            """)
    List<DoctorSchedule> lockOverlaps(String doctorId, String scheduleId, LocalDateTime startsAt, LocalDateTime endsAt);
}
