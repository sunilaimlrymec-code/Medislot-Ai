package com.medislot.appointment.dto;

import java.time.Instant;
import java.time.ZoneOffset;
import com.medislot.appointment.entity.AppointmentSlot;

public record SlotView(String id, String doctorId, Instant startsAt, Instant endsAt) {
    public static SlotView from(AppointmentSlot slot) {
        return new SlotView(slot.getId(), slot.getDoctorId(), slot.getStart().toInstant(ZoneOffset.UTC),
                slot.getEnd().toInstant(ZoneOffset.UTC));
    }
}
