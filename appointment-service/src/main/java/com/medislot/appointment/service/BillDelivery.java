package com.medislot.appointment.service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

import com.medislot.appointment.client.BillingClient;
import com.medislot.appointment.client.BillingClient.BillRequest;
import com.medislot.appointment.entity.Appointment;
import com.medislot.appointment.repository.AppointmentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.domain.PageRequest;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

@Service
@ConditionalOnProperty(name = "medislot.billing.delivery-enabled", havingValue = "true")
public class BillDelivery {
    private static final Logger log = LoggerFactory.getLogger(BillDelivery.class);
    private final AppointmentRepository appointments;
    private final BillingClient billing;
    private final KafkaTemplate<String, String> kafka;
    private final JsonMapper json;
    private final boolean kafkaMode;

    public BillDelivery(AppointmentRepository appointments, @Lazy BillingClient billing,
            KafkaTemplate<String, String> kafka, JsonMapper json,
            @Value("${medislot.billing.delivery-mode}") String mode) {
        this.appointments = appointments;
        this.billing = billing;
        this.kafka = kafka;
        this.json = json;
        this.kafkaMode = switch (mode) {
            case "rest" -> false;
            case "kafka" -> true;
            default -> throw new IllegalArgumentException("Billing delivery mode must be rest or kafka.");
        };
    }

    @Scheduled(fixedDelay = 5000)
    public void deliver() {
        // The committed appointment is the durable work item. No locks span delivery.
        for (var appointment : appointments.findAwaitingBills(now(), PageRequest.of(0, 20))) {
            deliver(appointment);
        }
    }

    private void deliver(Appointment appointment) {
        var request = new BillRequest(appointment.getPatientId(), appointment.getDoctorId(),
                appointment.getFee(), "INR");
        try {
            if (kafkaMode) {
                // The key identifies the appointment. Wait for broker acknowledgement before marking it sent.
                kafka.send("appointment.completed", appointment.getId(), json.writeValueAsString(request)).join();
            } else {
                billing.issue(appointment.getId(), request);
            }
        } catch (RuntimeException error) {
            log.warn("Bill delivery pending for appointment {} ({}).",
                    appointment.getId(), error.getClass().getSimpleName());
            appointments.deferBill(appointment.getId(), now().plusMinutes(1));
            return;
        }
        appointments.markBillDelivered(appointment.getId(), now());
    }

    private static LocalDateTime now() {
        return LocalDateTime.ofInstant(Instant.now().truncatedTo(ChronoUnit.MICROS), ZoneOffset.UTC);
    }
}
