package com.medislot.billing.repository;

import java.math.BigDecimal;
import java.util.Optional;

import com.medislot.billing.entity.Bill;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.*;

public interface BillRepository extends JpaRepository<Bill, String> {
    @Modifying
    @Query(value = """
            INSERT INTO bills (bill_id, invoice_number, appointment_id, patient_id, doctor_id,
                               consultation_fee, total_amount)
            VALUES (:id, CONCAT('INV-', :id), :id, :patientId, :doctorId, :fee, :fee)
            ON DUPLICATE KEY UPDATE bill_id = bill_id
            """, nativeQuery = true)
    void insertOnce(String id, String patientId, String doctorId, BigDecimal fee);

    Optional<Bill> findByAppointmentId(String appointmentId);

    Page<Bill> findByPatientId(String patientId, Pageable pageable);

    Page<Bill> findByPatientIdAndStatus(String patientId, Bill.Status status, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from Bill b where b.id = :id")
    Optional<Bill> lockById(String id);
}
