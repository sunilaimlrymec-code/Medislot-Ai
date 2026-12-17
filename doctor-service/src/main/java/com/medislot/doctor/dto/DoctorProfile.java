package com.medislot.doctor.dto;

import com.medislot.doctor.entity.Doctor;
import java.math.RoundingMode;

public record DoctorProfile(String doctorId, String fullName, String specialization, String qualification,
                            int experienceYears, String consultationFee, String currency, String description) {
    public static DoctorProfile from(Doctor doctor) {
        return new DoctorProfile(doctor.getId(), doctor.getFullName(), doctor.getSpecialization(),
                doctor.getQualification(), doctor.getExperienceYears(),
                doctor.getConsultationFee().setScale(2, RoundingMode.UNNECESSARY).toPlainString(),
                "INR", doctor.getDescription());
    }
}
