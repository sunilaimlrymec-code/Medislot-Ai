package com.medislot.appointment.service;

import java.time.*;
import java.util.*;
import com.medislot.appointment.dto.SchedulePublication;
import com.medislot.appointment.entity.AppointmentSlot;
import com.medislot.appointment.repository.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class SlotPublicationService {
    private static final Logger LOG = LoggerFactory.getLogger(SlotPublicationService.class);
    private final DoctorSlotPublicationRepository publications;
    private final AppointmentSlotRepository slots;

    public SlotPublicationService(DoctorSlotPublicationRepository publications, AppointmentSlotRepository slots) {
        this.publications = publications;
        this.slots = slots;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public SchedulePublication.Decision publish(String doctorId, SchedulePublication command) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status == STATUS_ROLLED_BACK) {
                        diagnostic("transaction_rollback", command);
                    } else if (status == STATUS_UNKNOWN) {
                        diagnostic("transaction_failure", command);
                    }
                }
            });
        }
        try {
            return reconcile(doctorId, command);
        } catch (DataAccessException | ClassCastException error) {
            diagnostic("repository_failure", command);
            throw error;
        }
    }

    private SchedulePublication.Decision reconcile(String doctorId, SchedulePublication command) {
        var start = utc(command.startsAt());
        var end = utc(command.endsAt());
        long seconds = Duration.between(start, end).getSeconds();
        int minutes = command.slotDurationMinutes();
        var duration = Duration.ofMinutes(minutes);
        if (start.getNano() != 0 || end.getNano() != 0 || seconds <= 0 || seconds >= 86400
                || (command.active() && (minutes < 5 || minutes > 240 || seconds % duration.getSeconds() != 0))) {
            throw invalidWindow();
        }

        publications.ensureExists(doctorId);
        var state = publications.lockByDoctor(doctorId).orElseThrow();
        if (state.getRevision() == command.revision() && command.commandId().toString().equals(state.getCommandId())) {
            return state.decision();
        }
        if (command.revision() != state.getRevision() + 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Publication revision is out of sequence.");
        }

        String scheduleId = command.scheduleId().toString();
        var current = slots.lockAffected(doctorId, scheduleId, start, end);
        Map<LocalDateTime, LocalDateTime> desired = new LinkedHashMap<>();
        if (command.active()) {
            for (LocalDateTime time = start; time.isBefore(end); time = time.plus(duration)) {
                desired.put(time, time.plus(duration));
            }
        }

        if (conflicts(current, desired, scheduleId, start, end)) {
            return state.record(command, false);
        }

        Set<LocalDateTime> existingStarts = new HashSet<>();
        for (var slot : current) {
            var targetEnd = desired.get(slot.getStart());
            if (targetEnd != null) {
                existingStarts.add(slot.getStart());
                if (slot.isRetired() || !slot.getEnd().equals(targetEnd)) {
                    slot.activate(scheduleId, targetEnd);
                }
            } else if (scheduleId.equals(slot.getSourceScheduleId())) {
                slot.retire();
            }
        }
        desired.forEach((startsAt, endsAt) -> {
            if (!existingStarts.contains(startsAt)) {
                slots.save(new AppointmentSlot(doctorId, scheduleId, startsAt, endsAt));
            }
        });
        return state.record(command, true);
    }

    private boolean conflicts(List<AppointmentSlot> current, Map<LocalDateTime, LocalDateTime> desired,
                              String scheduleId, LocalDateTime start, LocalDateTime end) {
        for (var slot : current) {
            boolean sameSchedule = scheduleId.equals(slot.getSourceScheduleId());
            var targetEnd = desired.get(slot.getStart());
            boolean unchanged = sameSchedule && slot.getEnd().equals(targetEnd);
            if (unchanged && !slot.isRetired()) {
                continue;
            }
            if (!sameSchedule && !slot.isRetired() && !desired.isEmpty()
                    && slot.getStart().isBefore(end) && slot.getEnd().isAfter(start)) {
                return true;
            }
            if (sameSchedule && (slot.getStatus() == AppointmentSlot.Status.BOOKED
                    || slots.hasActiveReservation(slot.getId()) != 0)) {
                return true;
            }
            if (targetEnd != null && !unchanged &&
                    (slots.hasAppointmentHistory(slot.getId()) != 0 ||
                     (!slot.isRetired() && slot.getStatus() == AppointmentSlot.Status.BLOCKED))) {
                return true;
            }
        }
        return false;
    }

    private static void diagnostic(String event, SchedulePublication command) {
        LOG.warn("PHASE5_PUBLICATION appointment {} {} {} 0", event, command.commandId(), command.revision());
    }

    private LocalDateTime utc(Instant instant) {
        if (instant.isBefore(Instant.parse("1000-01-01T00:00:00Z"))
                || instant.isAfter(Instant.parse("9999-12-31T23:59:59Z"))) {
            throw invalidWindow();
        }
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private ResponseStatusException invalidWindow() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use a bounded, aligned UTC window.");
    }
}
