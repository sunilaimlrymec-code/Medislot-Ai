package com.medislot.appointment.repository;

import java.util.Optional;
import com.medislot.appointment.entity.DoctorSlotPublication;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;

public interface DoctorSlotPublicationRepository extends JpaRepository<DoctorSlotPublication, String> {
    @Modifying
    @Query(value = """
            INSERT INTO doctor_slot_publications (doctor_id) VALUES (:doctorId)
            ON DUPLICATE KEY UPDATE doctor_id = doctor_id
            """, nativeQuery = true)
    void ensureExists(String doctorId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from DoctorSlotPublication p where p.doctorId = :doctorId")
    Optional<DoctorSlotPublication> lockByDoctor(String doctorId);
}
