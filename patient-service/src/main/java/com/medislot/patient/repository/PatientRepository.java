package com.medislot.patient.repository;

import java.util.Optional;

import com.medislot.patient.entity.Patient;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PatientRepository extends JpaRepository<Patient, String> {
    Optional<Patient> findByUser_Id(String userId);

    @EntityGraph(attributePaths = "user")
    @Query("""
            select p from Patient p join p.user u
            where u.role = com.medislot.patient.entity.Role.PATIENT
              and (:active is null or u.active = :active)
              and (:search = '' or locate(:search, lower(p.fullName)) > 0 or locate(:search, lower(u.email)) > 0)
            """)
    Page<Patient> findDirectory(@Param("search") String search, @Param("active") Boolean active, Pageable pageable);

    @EntityGraph(attributePaths = "user")
    @Query("select p from Patient p where p.id = :id and p.user.role = com.medislot.patient.entity.Role.PATIENT")
    Optional<Patient> findDirectoryPatient(@Param("id") String id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Patient p join fetch p.user u where p.id = :id and u.role = com.medislot.patient.entity.Role.PATIENT")
    Optional<Patient> lockDirectoryPatient(@Param("id") String id);
}
