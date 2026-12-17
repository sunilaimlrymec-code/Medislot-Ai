package com.medislot.doctor.dto;

import java.math.BigDecimal;
import jakarta.validation.constraints.*;

public record DoctorProfilePatch(
        @Size(max = 150) @Pattern(regexp = "(?sU).*\\S.*") String fullName,
        @Size(max = 100) @Pattern(regexp = "(?sU).*\\S.*") String specialization,
        @Size(max = 150) @Pattern(regexp = "(?sU).*\\S.*") String qualification,
        @Min(0) @Max(100) Integer experienceYears,
        @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal consultationFee,
        @Size(max = 4000) String description) { }
