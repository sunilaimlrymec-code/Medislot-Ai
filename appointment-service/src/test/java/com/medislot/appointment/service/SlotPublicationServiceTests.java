package com.medislot.appointment.service;

import java.time.*;
import java.util.*;
import com.medislot.appointment.dto.SchedulePublication;
import com.medislot.appointment.entity.*;
import com.medislot.appointment.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SlotPublicationServiceTests {
    private final DoctorSlotPublicationRepository publications = mock(DoctorSlotPublicationRepository.class);
    private final AppointmentSlotRepository slots = mock(AppointmentSlotRepository.class);
    private final SlotPublicationService service = new SlotPublicationService(publications, slots);
    private final String doctorId = UUID.randomUUID().toString();
    private final UUID scheduleId = UUID.randomUUID();
    private final DoctorSlotPublication state = new DoctorSlotPublication(doctorId);
    private final Instant start = Instant.parse("2030-02-01T09:00:00Z");
    private final Instant end = start.plusSeconds(3600);

    @BeforeEach
    void setup() {
        when(publications.lockByDoctor(doctorId)).thenReturn(Optional.of(state));
    }

    @Test
    void createsSlotsOnceAndReturnsRecordedDecisionOnRetry() {
        var command = command(1, true);
        var first = service.publish(doctorId, command);
        assertTrue(first.accepted());
        assertEquals(first, service.publish(doctorId, command));
        verify(slots, times(2)).save(any());
        verify(slots, times(1)).lockAffected(eq(doctorId), eq(scheduleId.toString()), any(), any());
        assertThrows(ResponseStatusException.class, () -> service.publish(doctorId, command(1, true)));
        assertThrows(ResponseStatusException.class, () -> service.publish(doctorId, command(3, true)));
    }

    @Test
    void retiresAvailableSlotsWithoutDeletingAndReusesTheirIds() {
        var slot = slot();
        when(slots.lockAffected(eq(doctorId), eq(scheduleId.toString()), any(), any())).thenReturn(List.of(slot));
        when(slots.hasActiveReservation(slot.getId())).thenReturn(0L);
        assertTrue(service.publish(doctorId, command(1, false)).accepted());
        assertTrue(slot.isRetired());
        assertEquals(AppointmentSlot.Status.BLOCKED, slot.getStatus());
        assertTrue(service.publish(doctorId, command(2, true)).accepted());
        assertFalse(slot.isRetired());
        assertEquals(AppointmentSlot.Status.AVAILABLE, slot.getStatus());
        verify(slots, times(1)).save(any());
        verify(slots, never()).delete(any());
    }

    @Test
    void rejectsRepurposingSlotWithAppointmentHistory() {
        var slot = slot();
        when(slots.lockAffected(eq(doctorId), anyString(), any(), any())).thenReturn(List.of(slot));
        when(slots.hasAppointmentHistory(slot.getId())).thenReturn(1L);
        var command = new SchedulePublication(UUID.randomUUID(), scheduleId, 1, start, end, 60, true);
        assertFalse(service.publish(doctorId, command).accepted());
        assertEquals(LocalDateTime.ofInstant(start.plusSeconds(1800), ZoneOffset.UTC), slot.getEnd());
        verify(slots, never()).save(any());

        when(slots.hasAppointmentHistory(slot.getId())).thenReturn(0L);
        var replacement = new SchedulePublication(UUID.fromString("d20966bd-e7c9-461d-a46a-73372b7ab89a"),
                scheduleId, 2, start, end, 60, true);
        assertTrue(service.publish(doctorId, replacement).accepted());
        assertEquals(LocalDateTime.ofInstant(end, ZoneOffset.UTC), slot.getEnd());
        verify(slots, never()).save(any());
    }

    @Test
    void refusesToDeactivateSlotWithActiveReservation() {
        var slot = slot();
        when(slots.lockAffected(eq(doctorId), anyString(), any(), any())).thenReturn(List.of(slot));
        when(slots.hasActiveReservation(slot.getId())).thenReturn(1L);
        var command = command(1, false);
        var rejected = service.publish(doctorId, command);
        assertFalse(rejected.accepted());
        assertEquals(rejected, service.publish(doctorId, command));
        assertEquals(AppointmentSlot.Status.AVAILABLE, slot.getStatus());
    }

    private SchedulePublication command(long revision, boolean active) {
        return new SchedulePublication(UUID.randomUUID(), scheduleId, revision, start, end, 30, active);
    }

    private AppointmentSlot slot() {
        return new AppointmentSlot(doctorId, scheduleId.toString(), LocalDateTime.ofInstant(start, ZoneOffset.UTC),
                LocalDateTime.ofInstant(start.plusSeconds(1800), ZoneOffset.UTC));
    }
}
