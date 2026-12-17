package com.medislot.billing.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;

import com.medislot.billing.entity.Bill;

public record BillView(String id, String invoiceNumber, String appointmentId, String patientId, String doctorId,
                       BigDecimal consultationFee, BigDecimal amount, String currency, Bill.Status status,
                       Instant createdAt, Instant paidAt) {
    public static BillView from(Bill bill) {
        var paidAt = bill.getPaidAt();
        return new BillView(bill.getId(), bill.getInvoiceNumber(), bill.getAppointmentId(), bill.getPatientId(),
                bill.getDoctorId(), bill.getConsultationFee(), bill.getAmount(), "INR", bill.getStatus(),
                bill.getCreatedAt().toInstant(ZoneOffset.UTC), paidAt == null ? null : paidAt.toInstant(ZoneOffset.UTC));
    }
}
