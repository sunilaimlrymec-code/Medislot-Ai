package com.medislot.doctor.service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import com.medislot.doctor.dto.DoctorProfileRequest;
import com.medislot.doctor.dto.DoctorProfilePatch;
import com.medislot.doctor.entity.Doctor;
import com.medislot.doctor.exception.DoctorException;
import com.medislot.doctor.repository.DoctorRepository;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class DoctorProfilesTests {
    private final DoctorRepository doctors = mock(DoctorRepository.class);
    private final DoctorProfiles profiles = new DoctorProfiles(doctors);
    private final String owner = UUID.randomUUID().toString();
    private final DoctorProfileRequest request = new DoctorProfileRequest("Fictional Doctor", "Cardiology", "MD",
            10, new BigDecimal("500.00"), "Fictional profile");

    @Test
    void createsAndRetrievesSafeClinicalProfile() {
        when(doctors.saveAndFlush(any(Doctor.class))).thenAnswer(call -> call.getArgument(0));
        var created = profiles.create(owner, request);
        Doctor doctor = new Doctor(owner, request);
        when(doctors.findByIdAndActiveTrue(doctor.getId())).thenReturn(Optional.of(doctor));
        assertEquals("INR", created.currency());
        assertEquals("500.00", created.consultationFee());
        assertEquals("Cardiology", profiles.get(doctor.getId()).specialization());
    }

    @Test
    void preventsDuplicateProfile() {
        when(doctors.existsByUserId(owner)).thenReturn(true);
        assertEquals("DUPLICATE_DOCTOR_PROFILE", assertThrows(DoctorException.class,
                () -> profiles.create(owner, request)).getCode());
        verify(doctors, never()).saveAndFlush(any(Doctor.class));
    }

    @Test
    void preventsUnauthorizedProfileModification() {
        var doctor = new Doctor(owner, request);
        when(doctors.lockById(doctor.getId())).thenReturn(Optional.of(doctor));
        var patch = new DoctorProfilePatch(null, null, null, null, null, "Updated description");
        assertEquals("FORBIDDEN", assertThrows(DoctorException.class,
                () -> profiles.update(doctor.getId(), UUID.randomUUID().toString(), patch)).getCode());
        assertEquals("Updated description", profiles.update(doctor.getId(), owner, patch).description());
        assertEquals("Cardiology", doctor.getSpecialization());
    }

    @Test
    void searchesBySpecializationWithStablePagination() {
        var doctor = new Doctor(owner, request);
        Pageable expected = PageRequest.of(1, 5, Sort.by("fullName", "id"));
        when(doctors.findByActiveTrueAndSpecializationIgnoreCase("cardiology", expected))
                .thenReturn(new PageImpl<>(List.of(doctor), expected, 6));
        var result = profiles.search(" cardiology ", 1, 5);
        assertEquals(1, result.page());
        assertEquals(5, result.size());
        assertEquals(6, result.totalElements());
        assertEquals(doctor.getId(), result.items().getFirst().doctorId());
        assertEquals("INVALID_INPUT", assertThrows(DoctorException.class, () -> profiles.search(" ", 0, 5)).getCode());
    }
}
