package com.medislot.appointment.service;

import java.time.LocalDateTime;
import java.util.Optional;
import com.medislot.appointment.entity.Appointment;
import com.medislot.appointment.entity.AppointmentSlot;
import com.medislot.appointment.entity.DoctorSlotPublication;
import com.medislot.appointment.repository.*;
import com.medislot.appointment.service.AppointmentIdentity.Caller;
import com.medislot.appointment.service.AppointmentIdentity.Role;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AppointmentsTests {
    private final AppointmentRepository repository = mock(AppointmentRepository.class);
    private final AppointmentSlotRepository slots = mock(AppointmentSlotRepository.class);
    private final DoctorSlotPublicationRepository locks = mock(DoctorSlotPublicationRepository.class);
    private final AppointmentReceipts receipts = mock(AppointmentReceipts.class);
    private final Appointments service = new Appointments(repository, slots, locks, receipts,
            mock(AppointmentIdentity.class), JsonMapper.builder().build());

    @Test
    void doctorCannotBook() {
        var caller = new Caller(null, Role.DOCTOR, null, null);
        assertStatus(HttpStatus.FORBIDDEN, () -> service.book(caller, null, null));
        verifyNoInteractions(repository, slots, locks, receipts);
    }

    @Test
    void protectsOwnershipBeforeStatusOrSlotChanges() {
        // Reuse the doctor and schedule identifiers from SlotJdbcMappingTests as distinct mock keys.
        String doctor = "1835e06e-128b-4b63-b542-792666fc8115";
        String existing = "fec26c9d-6e73-4763-a8f6-630c77793089";
        var appointment = mock(Appointment.class);
        when(repository.findDoctorId(existing)).thenReturn(Optional.of(doctor));
        when(repository.lockById(existing)).thenReturn(Optional.of(appointment));
        when(locks.lockByDoctor(doctor)).thenReturn(Optional.of(mock(DoctorSlotPublication.class)));
        when(appointment.getPatientId()).thenReturn(existing);

        assertStatus(HttpStatus.NOT_FOUND, () ->
                service.cancel(new Caller(null, Role.PATIENT, doctor, null), existing));

        var order = inOrder(locks, repository);
        order.verify(locks).lockByDoctor(doctor);
        order.verify(repository).lockById(existing);
        verify(appointment, never()).cancel(any(LocalDateTime.class));
        verifyNoInteractions(slots);
    }

    @Test
    void retiredSlotStaysBlockedWhenReleased() throws ReflectiveOperationException {
        var constructor = AppointmentSlot.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        var slot = constructor.newInstance();
        var retired = AppointmentSlot.class.getDeclaredField("retired");
        retired.setAccessible(true);
        retired.setBoolean(slot, true);
        slot.reserve();

        slot.release();

        assertEquals(AppointmentSlot.Status.BLOCKED, slot.getStatus());
        assertTrue(slot.isRetired());
    }

    @Test
    void keyWithDifferentInputIsRejectedBeforeLockingAnySlot() {
        var caller = new Caller(null, Role.PATIENT, null, null);
        when(receipts.lock(anyString(), anyString())).thenAnswer(call ->
                new AppointmentReceipts.Receipt(call.<String>getArgument(1).replace("BOOK:", "RESCHEDULE:"), null));

        assertStatus(HttpStatus.CONFLICT, () -> service.book(caller, null, null));

        verifyNoInteractions(slots, repository, locks);
        verify(receipts, never()).finish(anyString(), anyString());
    }

    private static void assertStatus(HttpStatus expected, Runnable request) {
        assertEquals(expected, assertThrows(ResponseStatusException.class, request::run).getStatusCode());
    }
}
