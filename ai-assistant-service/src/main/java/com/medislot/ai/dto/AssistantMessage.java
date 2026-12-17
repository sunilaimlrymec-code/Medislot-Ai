package com.medislot.ai.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public final class AssistantMessage {
    private AssistantMessage() { }

    public record Request(@NotBlank @Size(max = 1000) String message, UUID conversationId) { }
    public enum Status { ANSWERED, NEEDS_CLARIFICATION, CONFIRMATION_REQUIRED }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Response(UUID conversationId, Status status, String message, Results results, Proposal proposal,
            List<String> sources) {
        public Response(UUID conversationId, Status status, String message, Results results, Proposal proposal) {
            this(conversationId, status, message, results, proposal, null);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Results(List<Doctor> doctors, List<Slot> slots, List<Appointment> appointments, List<Bill> bills) { }
    public record Bill(UUID id, String amount, String currency, String status, Instant createdAt) { }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Doctor(UUID doctorId, String fullName, String specialization, String qualification,
            int experienceYears, String consultationFee, String currency, Integer reference) {
        public Doctor withReference(int number) {
            return new Doctor(doctorId, fullName, specialization, qualification, experienceYears,
                    consultationFee, currency, number);
        }
    }
    public record Slot(UUID id, UUID doctorId, Instant startsAt, Instant endsAt) { }
    public record Appointment(UUID id, UUID doctorId, UUID slotId, Instant startsAt, Instant endsAt, String status,
            String consultationFee, String currency) { }
    public record Proposal(UUID proposalId, String operation, Instant expiresAt, UUID appointmentId,
            Slot currentSlot, Slot destinationSlot) { }
}
