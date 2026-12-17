package com.medislot.appointment.dto;

import java.time.Instant;
import java.time.ZoneOffset;
import com.medislot.appointment.entity.Appointment;

public record AppointmentView(String id, String patientId, String doctorId, String slotId,
                              Instant startsAt, Instant endsAt, Appointment.Status status,
                              String consultationFee, String currency) {
    public static AppointmentView from(Appointment appointment) {
        var slot = appointment.getSlot();
        return new AppointmentView(appointment.getId(), appointment.getPatientId(), appointment.getDoctorId(),
                slot.getId(), slot.getStart().toInstant(ZoneOffset.UTC), slot.getEnd().toInstant(ZoneOffset.UTC),
                appointment.getStatus(), appointment.getFee().toPlainString(), "INR");
    }
}
