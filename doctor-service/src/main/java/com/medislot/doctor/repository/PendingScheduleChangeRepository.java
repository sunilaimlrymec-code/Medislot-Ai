package com.medislot.doctor.repository;

import com.medislot.doctor.entity.PendingScheduleChange;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PendingScheduleChangeRepository extends JpaRepository<PendingScheduleChange, String> { }
