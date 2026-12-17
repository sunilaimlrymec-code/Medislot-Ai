package com.medislot.billing.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "bills")
public class Bill {
    public enum Status { PENDING, PAID, CANCELLED }

    @Id
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "bill_id", length = 36)
    private String id;

    @Column(name = "invoice_number", length = 50, nullable = false)
    private String invoiceNumber;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "appointment_id", length = 36, nullable = false)
    private String appointmentId;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "patient_id", length = 36, nullable = false)
    private String patientId;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "doctor_id", length = 36, nullable = false)
    private String doctorId;

    @Column(name = "consultation_fee", precision = 12, scale = 2, nullable = false)
    private BigDecimal consultationFee;

    @Column(name = "total_amount", precision = 12, scale = 2, nullable = false)
    private BigDecimal amount;

    @Enumerated(EnumType.STRING)
    @Column(name = "payment_status", nullable = false)
    private Status status;

    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @JdbcTypeCode(SqlTypes.LOCAL_DATE_TIME)
    @Column(name = "paid_at")
    private LocalDateTime paidAt;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "payment_key_hash", length = 64)
    private String paymentKeyHash;

    protected Bill() { }

    public String getId() { return id; }
    public String getInvoiceNumber() { return invoiceNumber; }
    public String getAppointmentId() { return appointmentId; }
    public String getPatientId() { return patientId; }
    public String getDoctorId() { return doctorId; }
    public BigDecimal getConsultationFee() { return consultationFee; }
    public BigDecimal getAmount() { return amount; }
    public Status getStatus() { return status; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public LocalDateTime getPaidAt() { return paidAt; }
    public String getPaymentKeyHash() { return paymentKeyHash; }

    public void pay(String keyHash, LocalDateTime now) {
        if (status != Status.PENDING) {
            throw new IllegalStateException("Only pending bills can be paid.");
        }
        status = Status.PAID;
        paidAt = now;
        paymentKeyHash = keyHash;
    }
}
