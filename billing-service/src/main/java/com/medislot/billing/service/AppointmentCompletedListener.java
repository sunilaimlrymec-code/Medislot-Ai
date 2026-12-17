package com.medislot.billing.service;

import java.util.Map;
import java.util.UUID;

import com.medislot.billing.dto.BillRequest;
import jakarta.validation.Validator;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.stereotype.Component;
import org.springframework.util.backoff.FixedBackOff;
import tools.jackson.databind.json.JsonMapper;

@Component
@ConditionalOnProperty(name = "medislot.billing.delivery-mode", havingValue = "kafka")
public class AppointmentCompletedListener {
    private final Bills bills;
    private final JsonMapper json;
    private final Validator validator;

    public AppointmentCompletedListener(Bills bills, JsonMapper json, Validator validator) {
        this.bills = bills;
        this.json = json;
        this.validator = validator;
    }

    @KafkaListener(topics = "appointment.completed")
    public void consume(ConsumerRecord<String, String> record) {
        if (record.key() == null || record.value() == null) {
            throw new IllegalArgumentException("Appointment completion requires a key and payload.");
        }
        UUID appointmentId = UUID.fromString(record.key());
        if (!appointmentId.toString().equals(record.key())) {
            throw new IllegalArgumentException("Invalid appointment completion key.");
        }
        var request = json.readValue(record.value(), BillRequest.class);
        if (request == null || !validator.validate(request).isEmpty()) {
            throw new IllegalArgumentException("Invalid appointment completion payload.");
        }
        bills.issue(appointmentId.toString(), request);
    }

    @Bean
    static DefaultErrorHandler appointmentCompletionErrors() {
        // Keep the failed offset pending, including invalid records that need operator attention.
        var handler = new DefaultErrorHandler(new FixedBackOff(5000, FixedBackOff.UNLIMITED_ATTEMPTS));
        handler.setClassifications(Map.of(), true);
        return handler;
    }
}
