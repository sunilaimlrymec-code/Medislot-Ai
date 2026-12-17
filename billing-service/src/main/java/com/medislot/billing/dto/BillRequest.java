package com.medislot.billing.dto;

import java.math.BigDecimal;
import java.util.UUID;

import jakarta.validation.constraints.*;

public record BillRequest(
        @NotNull UUID patientId,
        @NotNull UUID doctorId,
        @NotNull @PositiveOrZero @Digits(integer = 10, fraction = 2) BigDecimal consultationFee,
        @NotNull @Pattern(regexp = "INR") String currency) { }
