package com.medislot.appointment.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import com.medislot.appointment.entity.AppointmentSlot;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;

public interface AppointmentSlotRepository extends JpaRepository<AppointmentSlot, String> {
    @Query("select s.doctorId from AppointmentSlot s where s.id = :id")
    Optional<String> findDoctorId(String id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from AppointmentSlot s where s.id = :id")
    Optional<AppointmentSlot> lockById(String id);

    @Query("""
            select s from AppointmentSlot s where s.doctorId = :doctorId
            and s.status = AVAILABLE
            and s.retired = false and s.start > :now and s.start >= :from and s.end <= :to
            and not exists (select a.id from Appointment a where a.slot = s
                and a.status <> CANCELLED)
            """)
    Page<AppointmentSlot> available(String doctorId, LocalDateTime now, LocalDateTime from,
                                    LocalDateTime to, Pageable page);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select s from AppointmentSlot s where s.doctorId = :doctorId and
            (s.sourceScheduleId = :scheduleId or (s.start < :endsAt and s.end > :startsAt))
            order by s.id asc
            """)
    List<AppointmentSlot> lockAffected(String doctorId, String scheduleId, LocalDateTime startsAt, LocalDateTime endsAt);

    @Query("select count(a) from Appointment a where a.slot.id = :slotId")
    long hasAppointmentHistory(String slotId);

    @Query("""
            select count(a) from Appointment a where a.slot.id = :slotId
            and a.status <> CANCELLED
            """)
    long hasActiveReservation(String slotId);
}
