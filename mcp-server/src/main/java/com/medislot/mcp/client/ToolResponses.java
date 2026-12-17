package com.medislot.mcp.client;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

public final class ToolResponses {
    private ToolResponses() { }

    public record Page<T>(List<T> items, int page, int size, long totalElements) { }
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Bill(String id, String amount, String currency, String status, Instant createdAt) { }
    public record Doctor(String doctorId, String fullName, String specialization, String qualification,
            int experienceYears, String consultationFee, String currency, String description) { }
    public record Slot(String id, String doctorId, Instant startsAt, Instant endsAt) { }
    @JsonIgnoreProperties("patientId")
    public record Appointment(String id, String doctorId, String slotId, Instant startsAt, Instant endsAt,
            String status, String consultationFee, String currency) { }
    public record Proposal(String status, String proposalId, String operation, Instant expiresAt,
            String appointmentId, Slot currentSlot, Slot destinationSlot) { }
    public enum Operation { BOOK, CANCEL, RESCHEDULE }
    public record ProposalRequest(Operation operation, UUID appointmentId, UUID slotId) { }
}
