package com.medislot.doctor.service;

import com.medislot.doctor.dto.*;
import com.medislot.doctor.entity.Doctor;
import com.medislot.doctor.exception.DoctorException;
import com.medislot.doctor.repository.DoctorRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class DoctorProfiles {
    private final DoctorRepository doctors;

    public DoctorProfiles(DoctorRepository doctors) {
        this.doctors = doctors;
    }

    @Transactional
    public DoctorProfile create(String userId, DoctorProfileRequest request) {
        if (doctors.existsByUserId(userId)) {
            throw duplicate();
        }
        try {
            return DoctorProfile.from(doctors.saveAndFlush(new Doctor(userId, request)));
        } catch (DataIntegrityViolationException exception) {
            if (exception.getCause() instanceof org.hibernate.exception.ConstraintViolationException constraint
                    && ("uq_doctors_user".equals(constraint.getConstraintName())
                        || "doctors.uq_doctors_user".equals(constraint.getConstraintName()))) {
                throw duplicate();
            }
            throw exception;
        }
    }

    @Transactional
    public DoctorProfile update(String id, String userId, DoctorProfilePatch request) {
        Doctor doctor = owned(doctors.lockById(id).orElseThrow(DoctorException::notFound), userId);
        doctor.patch(request);
        return DoctorProfile.from(doctor);
    }

    @Transactional(readOnly = true)
    public DoctorProfile get(String id) {
        return DoctorProfile.from(doctors.findByIdAndActiveTrue(id).orElseThrow(DoctorException::notFound));
    }

    @Transactional(readOnly = true)
    public DoctorPage search(String specialization, int page, int size) {
        if (specialization != null && specialization.isBlank()) {
            throw DoctorException.invalid("Specialization must contain text.");
        }
        var pageable = PageRequest.of(page, size, Sort.by("fullName", "id"));
        var found = specialization == null ? doctors.findByActiveTrue(pageable)
                : doctors.findByActiveTrueAndSpecializationIgnoreCase(specialization.strip(), pageable);
        return new DoctorPage(found.map(DoctorProfile::from).getContent(), page, size, found.getTotalElements());
    }

    @Transactional(readOnly = true)
    public DoctorProfile ownProfile(String userId) {
        return DoctorProfile.from(doctors.findByUserIdAndActiveTrue(userId).orElseThrow(DoctorException::notFound));
    }

    static Doctor owned(Doctor doctor, String userId) {
        if (!doctor.isActive() || !doctor.getUserId().equals(userId)) {
            throw DoctorException.forbidden();
        }
        return doctor;
    }

    private DoctorException duplicate() {
        return DoctorException.conflict("DUPLICATE_DOCTOR_PROFILE", "This doctor account already has a profile.");
    }
}
