package com.medislot.appointment.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.function.Supplier;

import com.medislot.appointment.dto.*;
import com.medislot.appointment.entity.Appointment;
import com.medislot.appointment.entity.AppointmentSlot;
import com.medislot.appointment.repository.*;
import com.medislot.appointment.service.AppointmentIdentity.Caller;
import com.medislot.appointment.service.AppointmentIdentity.Role;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

@Service
public class Appointments {
    private final AppointmentRepository appointments;
    private final AppointmentSlotRepository slots;
    private final DoctorSlotPublicationRepository doctors;
    private final AppointmentReceipts receipts;
    private final AppointmentIdentity identity;
    private final JsonMapper json;

    public Appointments(AppointmentRepository appointments, AppointmentSlotRepository slots,
                        DoctorSlotPublicationRepository doctors, AppointmentReceipts receipts,
                        AppointmentIdentity identity, JsonMapper json) {
        this.appointments = appointments;
        this.slots = slots;
        this.doctors = doctors;
        this.receipts = receipts;
        this.identity = identity;
        this.json = json;
    }

    @Transactional(readOnly = true)
    public PageView<SlotView> available(String doctorId, Instant from, Instant to, int page, int size) {
        if (!from.isBefore(to) || from.isBefore(Instant.parse("1000-01-01T00:00:00Z"))
                || to.isAfter(Instant.parse("9999-12-31T23:59:59.999999Z"))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use a valid UTC time range.");
        }
        var pageable = PageRequest.of(page, size, Sort.by("start", "id"));
        var lowerBound = utc(from.truncatedTo(ChronoUnit.MICROS));
        if (from.getNano() % 1000 != 0) {
            lowerBound = lowerBound.plusNanos(1000);
        }
        var upperBound = utc(to.truncatedTo(ChronoUnit.MICROS));
        return PageView.from(slots.available(doctorId, now(), lowerBound, upperBound, pageable).map(SlotView::from));
    }

    @Transactional(readOnly = true)
    public PageView<AppointmentView> list(Caller caller, int page, int size) {
        var pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "bookedAt", "id"));
        var found = switch (caller.role()) {
            case PATIENT -> appointments.findByPatientId(caller.profileId(), pageable);
            case DOCTOR -> appointments.findByDoctorId(caller.profileId(), pageable);
            case ADMIN -> appointments.findAll(pageable);
        };
        return PageView.from(found.map(AppointmentView::from));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AppointmentView book(Caller caller, String slotId, String key) {
        return book(caller, slotId, key, null);
    }

    // Proposal operations join the already-open confirmation transaction.
    AppointmentView book(Caller caller, String slotId, String key, Long expectedVersion) {
        if (caller.role() != Role.PATIENT) {
            throw forbidden();
        }
        return idempotent(caller, key, "BOOK:" + slotId, () -> {
            String doctorId = slots.findDoctorId(slotId).orElseThrow(Appointments::missing);
            var fee = identity.fee(doctorId, caller);
            lockDoctor(doctorId);
            var slot = lockSlot(slotId);
            requireSlotVersion(slot, expectedVersion);
            var now = now();
            requireAvailable(slot, now);
            slot.reserve();
            var appointment = appointments.save(new Appointment(caller.profileId(), slot, fee, now));
            return AppointmentView.from(appointment);
        });
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AppointmentView cancel(Caller caller, String id) {
        return cancel(caller, id, null);
    }

    AppointmentView cancel(Caller caller, String id, String expectedOriginalSlot) {
        var appointment = lockAppointment(id);
        requireOwnerOrAdmin(caller, appointment);
        requireConfirmed(appointment);
        requireOriginalSlot(appointment, expectedOriginalSlot);
        var slot = lockSlot(appointment.getSlot().getId());
        appointment.cancel(now());
        slot.release();
        return AppointmentView.from(appointment);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AppointmentView reschedule(Caller caller, String id, String slotId, String key) {
        return reschedule(caller, id, slotId, key, null, null);
    }

    AppointmentView reschedule(Caller caller, String id, String slotId, String key,
            String expectedOriginalSlot, Long expectedVersion) {
        if (caller.role() != Role.PATIENT && caller.role() != Role.ADMIN) {
            throw forbidden();
        }
        return idempotent(caller, key, "RESCHEDULE:" + id + ":" + slotId, () -> {
            var appointment = lockAppointment(id);
            requireOwnerOrAdmin(caller, appointment);
            requireConfirmed(appointment);
            requireOriginalSlot(appointment, expectedOriginalSlot);
            String originalId = appointment.getSlot().getId();
            if (originalId.equals(slotId)) {
                throw conflict("Choose a different slot.");
            }
            String destinationDoctor = slots.findDoctorId(slotId).orElseThrow(Appointments::missing);
            if (!appointment.getDoctorId().equals(destinationDoctor)) {
                throw conflict("Rescheduling requires a slot with the same doctor.");
            }

            boolean originalFirst = originalId.compareTo(slotId) < 0;
            var first = lockSlot(originalFirst ? originalId : slotId);
            var second = lockSlot(originalFirst ? slotId : originalId);
            var original = originalFirst ? first : second;
            var destination = originalFirst ? second : first;
            requireSlotVersion(destination, expectedVersion);
            requireAvailable(destination, now());
            original.release();
            destination.reserve();
            appointment.moveTo(destination);
            return AppointmentView.from(appointment);
        });
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AppointmentView complete(Caller caller, String id) {
        if (caller.role() != Role.DOCTOR) {
            throw forbidden();
        }
        var appointment = lockAppointment(id);
        if (!appointment.getDoctorId().equals(caller.profileId())) {
            throw missing();
        }
        requireConfirmed(appointment);
        var slot = lockSlot(appointment.getSlot().getId());
        if (now().isBefore(slot.getEnd())) {
            throw conflict("The slot must end before completion.");
        }
        appointment.complete();
        return AppointmentView.from(appointment);
    }

    private AppointmentView idempotent(Caller caller, String key, String input, Supplier<AppointmentView> mutation) {
        String receiptKey = receiptKey(caller.userId(), key);
        var receipt = receipts.lock(receiptKey, input);
        if (!receipt.input().equals(input)) {
            throw conflict("The idempotency key was already used for different input.");
        }
        if (receipt.response() != null) {
            return json.readValue(receipt.response(), AppointmentView.class);
        }
        var response = mutation.get();
        receipts.finish(receiptKey, json.writeValueAsString(response));
        return response;
    }

    private static String receiptKey(String userId, String key) {
        try {
            byte[] input = (userId + ":" + key).getBytes(StandardCharsets.US_ASCII);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private Appointment lockAppointment(String id) {
        String doctorId = appointments.findDoctorId(id).orElseThrow(Appointments::missing);
        lockDoctor(doctorId);
        return appointments.lockById(id).orElseThrow(Appointments::missing);
    }

    private AppointmentSlot lockSlot(String id) {
        return slots.lockById(id).orElseThrow(Appointments::missing);
    }

    private void lockDoctor(String doctorId) {
        // Publication acquires the same parent lock before touching any slot rows.
        doctors.ensureExists(doctorId);
        doctors.lockByDoctor(doctorId).orElseThrow();
    }

    private void requireAvailable(AppointmentSlot slot, LocalDateTime now) {
        if (slot.isRetired() || slot.getStatus() != AppointmentSlot.Status.AVAILABLE
                || !slot.getStart().isAfter(now) || slots.hasActiveReservation(slot.getId()) != 0) {
            throw conflict("The slot is no longer available.");
        }
    }

    private static void requireOriginalSlot(Appointment appointment, String expectedSlot) {
        if (expectedSlot != null && !expectedSlot.equals(appointment.getSlot().getId())) {
            throw conflict("The appointment changed after the proposal was created.");
        }
    }

    private static void requireSlotVersion(AppointmentSlot slot, Long expectedVersion) {
        if (expectedVersion != null && slot.getVersion() != expectedVersion) {
            throw conflict("The destination slot changed after the proposal was created.");
        }
    }

    private static void requireConfirmed(Appointment appointment) {
        if (appointment.getStatus() != Appointment.Status.CONFIRMED) {
            throw conflict("Only confirmed appointments can change.");
        }
    }

    private static void requireOwnerOrAdmin(Caller caller, Appointment appointment) {
        if (caller.role() == Role.ADMIN) {
            return;
        }
        if (caller.role() != Role.PATIENT) {
            throw forbidden();
        }
        if (!appointment.getPatientId().equals(caller.profileId())) {
            throw missing();
        }
    }

    private static LocalDateTime now() { return utc(Instant.now().truncatedTo(ChronoUnit.MICROS)); }

    private static LocalDateTime utc(Instant instant) { return LocalDateTime.ofInstant(instant, ZoneOffset.UTC); }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "The requested resource was not found.");
    }

    private static ResponseStatusException forbidden() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "Access is forbidden.");
    }

    private static ResponseStatusException conflict(String detail) {
        return new ResponseStatusException(HttpStatus.CONFLICT, detail);
    }
}
