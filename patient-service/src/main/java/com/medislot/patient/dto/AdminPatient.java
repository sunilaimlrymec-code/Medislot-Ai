package com.medislot.patient.dto;

import java.time.LocalDate;
import java.util.List;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PastOrPresent;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record AdminPatient(String patientId, String displayName, String email, String phone,
        LocalDate dateOfBirth, boolean active) {

    public record Page(List<AdminPatient> items, int page, int size, long totalElements, int totalPages) { }

    public record Update(
            @NotBlank @Size(max = 150) String displayName,
            @NotBlank @Email @Size(max = 254) String email,
            @Size(max = 32) @Pattern(regexp = "(?:\\+?[0-9][0-9 ().-]*|)") String phone,
            @PastOrPresent LocalDate dateOfBirth,
            @NotNull @AssertTrue Boolean confirmed) { }

    public record StatusChange(@NotNull Boolean active, @NotNull @AssertTrue Boolean confirmed) { }
}
