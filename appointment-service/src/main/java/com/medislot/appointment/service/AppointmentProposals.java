package com.medislot.appointment.service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import com.medislot.appointment.dto.*;
import com.medislot.appointment.entity.Appointment;
import com.medislot.appointment.entity.AppointmentProposal;
import com.medislot.appointment.entity.AppointmentProposal.Operation;
import com.medislot.appointment.entity.AppointmentSlot;
import com.medislot.appointment.repository.*;
import com.medislot.appointment.service.AppointmentIdentity.Caller;
import com.medislot.appointment.service.AppointmentIdentity.Role;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AppointmentProposals {
    private final AppointmentProposalRepository proposals;
    private final AppointmentRepository appointments;
    private final AppointmentSlotRepository slots;
    private final Appointments mutations;

    public AppointmentProposals(AppointmentProposalRepository proposals, AppointmentRepository appointments,
            AppointmentSlotRepository slots, Appointments mutations) {
        this.proposals = proposals;
        this.appointments = appointments;
        this.slots = slots;
        this.mutations = mutations;
    }

    @Transactional
    public ProposalView propose(Caller caller, ProposalRequest request) {
        requirePatient(caller);
        var operation = request.operation();
        if (operation == null || (request.appointmentId() != null) != (operation != Operation.BOOK)
                || (request.slotId() != null) != (operation != Operation.CANCEL)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The operation parameters are invalid.");
        }
        AppointmentSlot original = null;
        String appointmentId = null;
        if (request.appointmentId() != null) {
            appointmentId = request.appointmentId().toString();
            var appointment = appointments.findById(appointmentId).orElseThrow(AppointmentProposals::missing);
            if (!caller.profileId().equals(appointment.getPatientId())) {
                throw missing();
            }
            if (appointment.getStatus() != Appointment.Status.CONFIRMED) {
                throw conflict("Only confirmed appointments can change.");
            }
            original = appointment.getSlot();
        }

        var now = now();
        AppointmentSlot destination = null;
        if (request.slotId() != null) {
            destination = slots.findById(request.slotId().toString()).orElseThrow(AppointmentProposals::missing);
            if (destination.isRetired() || destination.getStatus() != AppointmentSlot.Status.AVAILABLE
                    || !destination.getStart().isAfter(now)
                    || (original != null && !original.getDoctorId().equals(destination.getDoctorId()))) {
                throw conflict("The destination slot is not available for this operation.");
            }
        }
        var expires = now.plusMinutes(5);
        if (destination != null && destination.getStart().isBefore(expires)) {
            expires = destination.getStart();
        }
        var id = UUID.randomUUID().toString();
        proposals.save(new AppointmentProposal(id, caller.userId(), caller.profileId(), operation, appointmentId,
                original == null ? null : original.getId(), destination == null ? null : destination.getId(),
                destination == null ? null : destination.getVersion(), expires));
        return new ProposalView("CONFIRMATION_REQUIRED", id, operation, expires.toInstant(ZoneOffset.UTC),
                appointmentId, original == null ? null : SlotView.from(original),
                destination == null ? null : SlotView.from(destination));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AppointmentView confirm(Caller caller, String id) {
        requirePatient(caller);
        var proposal = proposals.lockById(id).orElseThrow(AppointmentProposals::missing);
        if (!caller.userId().equals(proposal.getUserId()) || !caller.profileId().equals(proposal.getPatientId())) {
            throw missing();
        }
        var now = now();
        if (proposal.getConsumedAt() != null || !now.isBefore(proposal.getExpiresAt())) {
            throw conflict("The proposal has expired or was already confirmed.");
        }
        proposal.consume(now);
        // The leading control character reserves a namespace outside manual HTTP idempotency keys.
        var key = "\u0001proposal:" + id;
        return switch (proposal.getOperation()) {
            case BOOK -> mutations.book(caller, proposal.getDestinationSlotId(), key, proposal.getDestinationVersion());
            case CANCEL -> mutations.cancel(caller, proposal.getAppointmentId(), proposal.getOriginalSlotId());
            case RESCHEDULE -> mutations.reschedule(caller, proposal.getAppointmentId(),
                    proposal.getDestinationSlotId(), key, proposal.getOriginalSlotId(), proposal.getDestinationVersion());
        };
    }

    private static void requirePatient(Caller caller) {
        if (caller.role() != Role.PATIENT || caller.userId() == null || caller.profileId() == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Patient access is required.");
        }
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "The requested resource was not found.");
    }

    private static ResponseStatusException conflict(String detail) {
        return new ResponseStatusException(HttpStatus.CONFLICT, detail);
    }
}
