package com.medislot.doctor.service;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import com.medislot.doctor.client.AppointmentPublicationClient;
import com.medislot.doctor.dto.*;
import com.medislot.doctor.entity.*;
import com.medislot.doctor.exception.DoctorException;
import com.medislot.doctor.repository.*;
import feign.FeignException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DoctorSchedulesTests {
    private final DoctorRepository doctors = mock(DoctorRepository.class);
    private final DoctorScheduleRepository schedules = mock(DoctorScheduleRepository.class);
    private final PendingScheduleChangeRepository pending = mock(PendingScheduleChangeRepository.class);
    private final AppointmentPublicationClient appointments = mock(AppointmentPublicationClient.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final String user = UUID.randomUUID().toString();
    private final Doctor doctor = new Doctor(user,
            new DoctorProfileRequest("Demo Doctor", "Cardiology", "MD", 10, BigDecimal.TEN, null));
    private final DoctorSchedules service = new DoctorSchedules(doctors, schedules, pending, appointments,
            Base64.getEncoder().encodeToString(new java.security.SecureRandom().generateSeed(32)), transactions);
    private final AtomicReference<PendingScheduleChange> staged = new AtomicReference<>();
    private final String doctorId = doctor.getId();

    @BeforeEach
    void setup() {
        when(doctors.lockById(doctorId)).thenReturn(Optional.of(doctor));
        when(transactions.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        when(pending.findById(doctorId)).thenAnswer(call -> Optional.ofNullable(staged.get()));
        when(pending.save(any())).thenAnswer(call -> {
            PendingScheduleChange item = call.getArgument(0);
            staged.set(item);
            return item;
        });
        when(appointments.publish(eq(doctorId), any(), startsWith("Bearer "))).thenAnswer(call -> accepted(call.getArgument(1)));
    }

    @Test
    void createsAndPublishesUtcSchedule() {
        var result = service.save(doctorId, user, null, window(9, 0, 10, 0));
        assertEquals("PUBLISHED", result.publicationStatus());
        assertEquals(Instant.parse("2030-02-01T03:30:00Z"), result.schedule().startsAt());
        verify(schedules).save(any(DoctorSchedule.class));
        assertEquals(1, doctor.getScheduleRevision());
        assertFalse(staged.get().isPending());
    }

    @Test
    void rejectsInvalidRangesMisalignmentAndDaylightSaving() {
        assertThrows(DoctorException.class, () -> service.save(doctorId, user, null, window(10, 0, 9, 0)));
        assertThrows(DoctorException.class, () -> service.save(doctorId, user, null, window(9, 1, 10, 1)));
        var gap = new ScheduleRequest(LocalDate.of(2030, 3, 10), LocalTime.of(2, 0), LocalTime.of(3, 0),
                "America/New_York", 30);
        assertThrows(DoctorException.class, () -> service.save(doctorId, user, null, gap));
        verifyNoInteractions(appointments);
    }

    @Test
    void checksOwnershipAndOverlapsBeforePublishing() {
        assertEquals("FORBIDDEN", assertThrows(DoctorException.class,
                () -> service.save(doctorId, UUID.randomUUID().toString(), null, window(9, 0, 10, 0))).getCode());
        var existing = new DoctorSchedule(UUID.randomUUID().toString(), doctor, ScheduleRules.resolve(window(9, 0, 10, 0)));
        when(schedules.lockOverlaps(eq(doctorId), anyString(), any(), any())).thenReturn(List.of(existing));
        assertEquals("SCHEDULE_OVERLAP", assertThrows(DoctorException.class,
                () -> service.save(doctorId, user, null, window(9, 30, 10, 30))).getCode());
        verify(pending, never()).save(any());
        verifyNoInteractions(appointments);
    }

    @Test
    void rejectsOverlappingUpdateBeforeStagingOrPublishingAndKeepsOriginalWindow() {
        String id = UUID.randomUUID().toString();
        var current = new DoctorSchedule(id, doctor, ScheduleRules.resolve(window(8, 0, 9, 0)));
        var other = new DoctorSchedule(UUID.randomUUID().toString(), doctor, ScheduleRules.resolve(window(9, 0, 10, 0)));
        var replacement = window(9, 30, 10, 30);
        var resolved = ScheduleRules.resolve(replacement);
        when(schedules.findById(id)).thenReturn(Optional.of(current));
        when(schedules.lockOverlaps(doctorId, id, resolved.getStartsAt(), resolved.getEndsAt()))
                .thenReturn(List.of(other));

        var conflict = assertThrows(DoctorException.class, () -> service.save(doctorId, user, id, replacement));
        assertEquals(HttpStatus.CONFLICT, conflict.getStatus());
        assertEquals("SCHEDULE_OVERLAP", conflict.getCode());
        assertEquals(LocalTime.of(8, 0), current.getWindow().getStartTime());
        verify(pending, never()).save(any());
        verifyNoInteractions(appointments);
    }

    @Test
    void acceptsAdjacentWindowsAndScopesChecksToTheirDoctor() {
        var secondDoctor = new Doctor(UUID.randomUUID().toString(),
                new DoctorProfileRequest("Test profile", "Test specialty", "Test qualification", 0, BigDecimal.ZERO, null));
        String secondId = secondDoctor.getId();
        when(doctors.lockById(secondId)).thenReturn(Optional.of(secondDoctor));
        when(pending.findById(secondId)).thenReturn(Optional.empty()).thenAnswer(call -> Optional.of(staged.get()));
        when(appointments.publish(eq(secondId), any(), startsWith("Bearer ")))
                .thenAnswer(call -> accepted(call.getArgument(1)));
        var firstWindow = window(10, 0, 12, 0);
        var nextWindow = window(12, 0, 14, 0);

        var first = service.save(doctorId, user, null, firstWindow);
        var adjacent = service.save(doctorId, user, null, nextWindow);
        var simultaneous = service.save(secondId, secondDoctor.getUserId(), null, firstWindow);

        assertEquals("PUBLISHED", adjacent.publicationStatus());
        assertEquals("PUBLISHED", simultaneous.publicationStatus());
        assertEquals(first.schedule().endsAt(), adjacent.schedule().startsAt());
        assertEquals(first.schedule().startsAt(), simultaneous.schedule().startsAt());
        var resolved = ScheduleRules.resolve(firstWindow);
        verify(schedules).lockOverlaps(doctorId, first.scheduleId(), resolved.getStartsAt(), resolved.getEndsAt());
        verify(schedules).lockOverlaps(secondId, simultaneous.scheduleId(), resolved.getStartsAt(), resolved.getEndsAt());
        var order = inOrder(doctors, schedules, pending, appointments);
        order.verify(doctors).lockById(doctorId);
        order.verify(schedules).lockOverlaps(eq(doctorId), eq(first.scheduleId()), any(), any());
        order.verify(pending).save(any());
        order.verify(appointments).publish(eq(doctorId), any(), anyString());
    }

    @Test
    void updatesAndDeactivatesExistingWindow() {
        String id = UUID.randomUUID().toString();
        var existing = new DoctorSchedule(id, doctor, ScheduleRules.resolve(window(9, 0, 10, 0)));
        when(schedules.findById(id)).thenReturn(Optional.of(existing));
        assertEquals(LocalTime.of(11, 0), service.save(doctorId, user, id, window(11, 0, 12, 0)).schedule().startTime());
        assertFalse(service.deactivate(doctorId, user, id).schedule().active());
        assertEquals(2, doctor.getScheduleRevision());
        verify(schedules, never()).delete(any());
    }

    @Test
    void retriesFailedDownstreamWithTheSameCommand() {
        var command = new AtomicReference<Publication>();
        when(appointments.publish(eq(doctorId), any(), anyString())).thenAnswer(call -> {
            Publication publication = call.getArgument(1);
            if (command.getAndSet(publication) == null) {
                throw mock(FeignException.class);
            }
            return accepted(publication);
        });
        assertEquals("PENDING", service.save(doctorId, user, null, window(9, 0, 10, 0)).publicationStatus());
        Publication first = command.get();
        verify(schedules, never()).save(any());
        UUID differentCommand = UUID.fromString("d20966bd-e7c9-461d-a46a-73372b7ab89a");
        assertEquals("PUBLICATION_COMMAND_CHANGED", assertThrows(DoctorException.class,
                () -> service.retry(doctorId, user, differentCommand)).getCode());
        verify(appointments, times(1)).publish(eq(doctorId), any(), anyString());
        assertEquals("PUBLISHED", service.retry(doctorId, user, UUID.fromString(first.commandId())).publicationStatus());
        assertEquals(first, command.get());
        verify(schedules, times(1)).save(any());
    }

    @Test
    void rejectsDownstreamConflictWithoutChangingApprovedSchedule() {
        when(appointments.publish(eq(doctorId), any(), anyString())).thenAnswer(call -> {
            Publication command = call.getArgument(1);
            return new Publication.Decision(command.commandId(), command.revision(), false);
        });
        assertEquals("SLOT_CONFLICT", assertThrows(DoctorException.class,
                () -> service.save(doctorId, user, null, window(9, 0, 10, 0))).getCode());
        verify(schedules, never()).save(any());
        assertFalse(staged.get().isPending());
        assertEquals(1, doctor.getScheduleRevision());
    }

    @Test
    void concurrentEditCannotOvertakeInFlightPublication() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        when(appointments.publish(eq(doctorId), any(), anyString())).thenAnswer(call -> {
            started.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return accepted(call.getArgument(1));
        });
        try (var executor = Executors.newSingleThreadExecutor()) {
            var first = executor.submit(() -> service.save(doctorId, user, null, window(9, 0, 10, 0)));
            try {
                assertTrue(started.await(5, TimeUnit.SECONDS));
                var conflict = assertThrows(DoctorException.class,
                        () -> service.save(doctorId, user, null, window(9, 30, 10, 30)));
                assertEquals(HttpStatus.CONFLICT, conflict.getStatus());
                assertEquals("PUBLICATION_PENDING", conflict.getCode());
            } finally {
                release.countDown();
            }
            assertEquals("PUBLISHED", first.get(5, TimeUnit.SECONDS).publicationStatus());
        }
        verify(appointments, times(1)).publish(eq(doctorId), any(), anyString());
        verify(pending, times(1)).save(any());
        verify(schedules, times(1)).save(any());
    }

    private ScheduleRequest window(int startHour, int startMinute, int endHour, int endMinute) {
        return new ScheduleRequest(LocalDate.of(2030, 2, 1), LocalTime.of(startHour, startMinute),
                LocalTime.of(endHour, endMinute), "Asia/Kolkata", 30);
    }

    private Publication.Decision accepted(Publication command) {
        return new Publication.Decision(command.commandId(), command.revision(), true);
    }
}
