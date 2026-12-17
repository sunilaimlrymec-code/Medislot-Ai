package com.medislot.doctor.dto;

import java.math.BigDecimal;
import jakarta.validation.constraints.*;

public record DoctorProfileRequest(
        @NotBlank @Size(max = 150) String fullName,
        @NotBlank @Size(max = 100) String specialization,
        @NotBlank @Size(max = 150) String qualification,
        @NotNull @Min(0) @Max(100) Integer experienceYears,
        @NotNull @DecimalMin("0.00") @Digits(integer = 10, fraction = 2) BigDecimal consultationFee,
        @Size(max = 4000) String description) { }
