package com.medislot.appointment.dto;

import java.util.UUID;

import com.medislot.appointment.entity.AppointmentProposal.Operation;
import jakarta.validation.constraints.NotNull;

public record ProposalRequest(@NotNull Operation operation, UUID appointmentId, UUID slotId) { }
