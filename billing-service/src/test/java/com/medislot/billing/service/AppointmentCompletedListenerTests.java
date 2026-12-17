package com.medislot.billing.service;

import java.math.BigDecimal;
import java.util.Optional;

import com.medislot.billing.entity.Bill;
import com.medislot.billing.repository.BillRepository;
import jakarta.validation.Validation;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.dao.TransientDataAccessResourceException;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class AppointmentCompletedListenerTests {
    private static final String APPOINTMENT = "c6231641-a0be-4256-9efa-25823e98d768";
    private static final String PATIENT = "a4e13022-1dd5-49e3-b766-c97cf2919ac2";
    private static final String DOCTOR = "1835e06e-128b-4b63-b542-792666fc8115";
    private static final BigDecimal FEE = new BigDecimal("800.00");

    private final BillRepository repository = mock(BillRepository.class);
    private final ConsumerRecord<String, String> record = new ConsumerRecord<>("appointment.completed", 0, 0,
            APPOINTMENT, """
            {"patientId":"%s","doctorId":"%s","consultationFee":%s,"currency":"INR"}
            """.formatted(PATIENT, DOCTOR, FEE));

    @Test
    void repeatedDeliveryUsesTheExistingAtomicInsertWithTheSameSnapshot() {
        givenExistingBill();
        try (var validators = Validation.buildDefaultValidatorFactory()) {
            var listener = new AppointmentCompletedListener(
                    new Bills(repository), JsonMapper.builder().build(), validators.getValidator());

            listener.consume(record);
            listener.consume(record);
        }
        verify(repository, times(2)).insertOnce(APPOINTMENT, PATIENT, DOCTOR, FEE);
        verify(repository, never()).save(any(Bill.class));
    }

    @Test
    void propagatesBillingFailureAndProcessesTheRetriedRecord() {
        givenExistingBill();
        doThrow(new TransientDataAccessResourceException("Billing database unavailable")).doNothing()
                .when(repository).insertOnce(APPOINTMENT, PATIENT, DOCTOR, FEE);
        try (var validators = Validation.buildDefaultValidatorFactory()) {
            var listener = new AppointmentCompletedListener(
                    new Bills(repository), JsonMapper.builder().build(), validators.getValidator());

            assertThrows(TransientDataAccessResourceException.class, () -> listener.consume(record));
            verify(repository, never()).findByAppointmentId(APPOINTMENT);
            listener.consume(record);
        }
        verify(repository).findByAppointmentId(APPOINTMENT);
    }

    private void givenExistingBill() {
        var existing = mock(Bill.class);
        when(existing.getPatientId()).thenReturn(PATIENT);
        when(existing.getDoctorId()).thenReturn(DOCTOR);
        when(existing.getConsultationFee()).thenReturn(FEE);
        when(repository.findByAppointmentId(APPOINTMENT)).thenReturn(Optional.of(existing));
    }
}
