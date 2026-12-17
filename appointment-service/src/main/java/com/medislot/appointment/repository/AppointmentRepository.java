package com.medislot.appointment.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import com.medislot.appointment.entity.Appointment;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.*;
import org.springframework.transaction.annotation.Transactional;

public interface AppointmentRepository extends JpaRepository<Appointment, String> {
    @Query(value = """
            SELECT * FROM appointments
            WHERE appointment_status = 'COMPLETED' AND bill_delivered_at IS NULL
              AND (bill_retry_at IS NULL OR bill_retry_at <= :now)
            ORDER BY COALESCE(bill_retry_at, booked_at), appointment_id
            """, nativeQuery = true)
    List<Appointment> findAwaitingBills(LocalDateTime now, Pageable page);

    @Transactional
    @Modifying
    @Query(value = """
            UPDATE appointments SET bill_delivered_at = :now, bill_retry_at = NULL
            WHERE appointment_id = :id AND appointment_status = 'COMPLETED' AND bill_delivered_at IS NULL
            """, nativeQuery = true)
    void markBillDelivered(String id, LocalDateTime now);

    @Transactional
    @Modifying
    @Query(value = """
            UPDATE appointments SET bill_retry_at = :retryAt
            WHERE appointment_id = :id AND appointment_status = 'COMPLETED' AND bill_delivered_at IS NULL
            """, nativeQuery = true)
    void deferBill(String id, LocalDateTime retryAt);

    @Query("select a.doctorId from Appointment a where a.id = :id")
    Optional<String> findDoctorId(String id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Appointment a where a.id = :id")
    Optional<Appointment> lockById(String id);

    @EntityGraph(attributePaths = "slot")
    Page<Appointment> findByPatientId(String patientId, Pageable page);

    @EntityGraph(attributePaths = "slot")
    Page<Appointment> findByDoctorId(String doctorId, Pageable page);

    @Override
    @EntityGraph(attributePaths = "slot")
    Page<Appointment> findAll(Pageable page);
}
