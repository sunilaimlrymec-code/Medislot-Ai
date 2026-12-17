package com.medislot.ai.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import com.medislot.ai.dto.AssistantMessage.*;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;

final class McpData {
    private McpData() { }

    static <T> List<T> page(JsonNode data, Function<JsonNode, T> decode) {
        return checked(() -> {
            var items = data.path("items");
            require(items.isArray() && items.size() <= Conversations.MAX_RESULTS);
            var values = new ArrayList<T>();
            for (var item : items) { values.add(decode.apply(item)); }
            return List.copyOf(values);
        });
    }

    static Doctor doctor(JsonNode data) {
        return checked(() -> {
            var experience = data.path("experienceYears");
            require(experience.isIntegralNumber() && experience.asInt() >= 0 && experience.asInt() <= 100);
            return new Doctor(id(data, "doctorId"), text(data, "fullName", 160),
                    text(data, "specialization", 100), text(data, "qualification", 160),
                    experience.asInt(), money(data, "consultationFee"), currency(data), null);
        });
    }

    static Slot slot(JsonNode data) {
        return checked(() -> {
            var start = instant(data, "startsAt");
            var end = instant(data, "endsAt");
            require(start.isBefore(end));
            return new Slot(id(data, "id"), id(data, "doctorId"), start, end);
        });
    }

    static Bill bill(JsonNode data) {
        return checked(() -> {
            var status = text(data, "status", 16);
            require(Set.of("PENDING", "PAID", "CANCELLED").contains(status));
            return new Bill(id(data, "id"), money(data, "amount"), currency(data), status, instant(data, "createdAt"));
        });
    }

    static Appointment appointment(JsonNode data) {
        return checked(() -> {
            var start = instant(data, "startsAt");
            var end = instant(data, "endsAt");
            var status = text(data, "status", 16);
            require(start.isBefore(end) && Set.of("CONFIRMED", "CANCELLED", "COMPLETED").contains(status));
            return new Appointment(id(data, "id"), id(data, "doctorId"), id(data, "slotId"),
                    start, end, status, money(data, "consultationFee"), currency(data));
        });
    }

    static Proposal proposal(JsonNode data, String operation, UUID appointmentId, UUID slotId) {
        return checked(() -> {
            var isBook = operation.equals("BOOK");
            var isCancel = operation.equals("CANCEL");
            require("CONFIRMATION_REQUIRED".equals(text(data, "status", 32))
                    && operation.equals(text(data, "operation", 16)));
            var expiresAt = instant(data, "expiresAt");
            if (!expiresAt.isAfter(Instant.now())) {
                throw new AssistantFailure(HttpStatus.CONFLICT, "PROPOSAL_EXPIRED", "The proposal expired. Request a new proposal.");
            }
            var current = isBook ? null : slot(data.path("currentSlot"));
            var destination = isCancel ? null : slot(data.path("destinationSlot"));
            require(isBook ? data.path("appointmentId").isNull() || data.path("appointmentId").isMissingNode()
                    : appointmentId.equals(id(data, "appointmentId")));
            require(isCancel || slotId.equals(destination.id()));
            require(current == null || destination == null || (current.doctorId().equals(destination.doctorId())
                    && !current.id().equals(destination.id())));
            return new Proposal(id(data, "proposalId"), operation, expiresAt, appointmentId, current, destination);
        });
    }

    private static UUID id(JsonNode data, String field) {
        var value = text(data, field, 36);
        var id = UUID.fromString(value);
        require(id.toString().equals(value));
        return id;
    }

    private static Instant instant(JsonNode data, String field) {
        return Instant.parse(text(data, field, 40));
    }

    private static String money(JsonNode data, String field) {
        var amount = text(data, field, 13);
        require(amount.matches("[0-9]{1,10}(\\.[0-9]{1,2})?"));
        return new BigDecimal(amount).setScale(2).toPlainString();
    }

    private static String currency(JsonNode data) {
        require("INR".equals(text(data, "currency", 3)));
        return "INR";
    }

    private static String text(JsonNode data, String field, int max) {
        var node = data.path(field);
        require(node.isString());
        var value = node.asString();
        require(!value.isBlank() && value.length() <= max && value.codePoints().noneMatch(Character::isISOControl));
        return value;
    }

    private static <T> T checked(java.util.function.Supplier<T> decode) {
        try { return decode.get(); }
        catch (AssistantFailure failure) { throw failure; }
        catch (RuntimeException invalid) { throw AppointmentMcp.invalidResponse(); }
    }

    private static void require(boolean condition) {
        if (!condition) { throw AppointmentMcp.invalidResponse(); }
    }
}
