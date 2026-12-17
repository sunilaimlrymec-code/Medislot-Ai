package com.medislot.appointment.dto;

import java.time.Instant;

import com.medislot.appointment.entity.AppointmentProposal.Operation;

public record ProposalView(String status, String proposalId, Operation operation, Instant expiresAt,
        String appointmentId, SlotView currentSlot, SlotView destinationSlot) { }
