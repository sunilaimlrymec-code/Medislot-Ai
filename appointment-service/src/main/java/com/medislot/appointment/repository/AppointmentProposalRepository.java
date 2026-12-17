package com.medislot.appointment.repository;

import java.util.Optional;

import com.medislot.appointment.entity.AppointmentProposal;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface AppointmentProposalRepository extends JpaRepository<AppointmentProposal, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from AppointmentProposal p where p.id = :id")
    Optional<AppointmentProposal> lockById(String id);
}
