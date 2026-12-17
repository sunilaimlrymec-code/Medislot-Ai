package com.medislot.doctor.repository;

import java.util.Optional;
import com.medislot.doctor.entity.Doctor;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.repository.*;

public interface DoctorRepository extends JpaRepository<Doctor, String> {
    boolean existsByUserId(String userId);
    Optional<Doctor> findByUserIdAndActiveTrue(String userId);
    Optional<Doctor> findByIdAndActiveTrue(String id);
    Page<Doctor> findByActiveTrue(Pageable pageable);
    Page<Doctor> findByActiveTrueAndSpecializationIgnoreCase(String specialization, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from Doctor d where d.id = :id")
    Optional<Doctor> lockById(String id);
}
