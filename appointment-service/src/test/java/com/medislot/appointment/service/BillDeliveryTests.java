package com.medislot.appointment.service;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import com.medislot.appointment.client.BillingClient;
import com.medislot.appointment.client.BillingClient.BillRequest;
import com.medislot.appointment.entity.Appointment;
import com.medislot.appointment.repository.AppointmentRepository;
import feign.FeignException;
import org.junit.jupiter.api.Test;
import org.apache.kafka.common.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class BillDeliveryTests {
    private final AppointmentRepository appointments = mock(AppointmentRepository.class);
    private final BillingClient billing = mock(BillingClient.class);
    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final BillDelivery delivery = new BillDelivery(appointments, billing, kafka, json, "rest");
    private final Appointment appointment = mock(Appointment.class);

    @Test
    void sendsTheStoredSnapshotBeforeAcknowledgingDelivery() {
        String id = mock(UUID.class).toString();
        String patient = mock(UUID.class).toString();
        String doctor = mock(UUID.class).toString();
        var fee = mock(BigDecimal.class);
        when(appointment.getId()).thenReturn(id);
        when(appointment.getPatientId()).thenReturn(patient);
        when(appointment.getDoctorId()).thenReturn(doctor);
        when(appointment.getFee()).thenReturn(fee);
        when(appointments.findAwaitingBills(any(), any())).thenReturn(List.of(appointment));

        delivery.deliver();

        var order = inOrder(billing, appointments);
        order.verify(billing).issue(id, new BillRequest(patient, doctor, fee, "INR"));
        order.verify(appointments).markBillDelivered(eq(id), any());
        verifyNoInteractions(kafka);
    }

    @Test
    void keepsAnUncertainDeliveryPendingAndAcknowledgesASuccessfulRetry() {
        String id = mock(UUID.class).toString();
        when(appointment.getId()).thenReturn(id);
        when(appointments.findAwaitingBills(any(), any())).thenReturn(List.of(appointment));
        var failure = mock(FeignException.class);
        when(failure.status()).thenReturn(503);
        doThrow(failure).doNothing().when(billing).issue(eq(id), any());

        delivery.deliver();
        verify(appointments).deferBill(eq(id), any());
        verify(appointments, never()).markBillDelivered(eq(id), any());

        delivery.deliver();
        verify(billing, times(2)).issue(eq(id), any());
        verify(appointments).markBillDelivered(eq(id), any());
    }

    @Test
    void makesNoBillingCallWithoutPendingCompletedAppointments() {
        when(appointments.findAwaitingBills(any(), any())).thenReturn(List.of());

        delivery.deliver();

        verifyNoInteractions(billing);
    }

    @Test
    void publishesTheStoredSnapshotAndAcknowledgesOnlyAfterTheBrokerResponds() {
        givenCompletedAppointment();
        String id = appointment.getId();
        when(kafka.send(eq("appointment.completed"), eq(id), anyString())).thenAnswer(call -> {
            assertEquals(new BillRequest(appointment.getPatientId(), appointment.getDoctorId(),
                    appointment.getFee(), "INR"), json.readValue(call.getArgument(2, String.class), BillRequest.class));
            verify(appointments, never()).markBillDelivered(eq(id), any());
            return CompletableFuture.completedFuture(null);
        });

        new BillDelivery(appointments, billing, kafka, json, "kafka").deliver();

        verify(appointments).markBillDelivered(eq(id), any());
        verify(appointments, never()).deferBill(eq(id), any());
        verifyNoInteractions(billing);
    }

    @Test
    void retriesAfterTheBrokerFailsAndAcknowledgesTheSuccessfulAttempt() {
        givenCompletedAppointment();
        String id = appointment.getId();
        var failed = CompletableFuture.<SendResult<String, String>>failedFuture(new KafkaException("Broker unavailable"));
        when(kafka.send(eq("appointment.completed"), eq(id), anyString()))
                .thenReturn(failed).thenReturn(CompletableFuture.completedFuture(null));
        var kafkaDelivery = new BillDelivery(appointments, billing, kafka, json, "kafka");

        kafkaDelivery.deliver();
        verify(appointments).deferBill(eq(id), any());
        verify(appointments, never()).markBillDelivered(eq(id), any());

        kafkaDelivery.deliver();
        verify(kafka, times(2)).send(eq("appointment.completed"), eq(id), anyString());
        verify(appointments).markBillDelivered(eq(id), any());
        verifyNoInteractions(billing);
    }

    private void givenCompletedAppointment() {
        when(appointment.getId()).thenReturn("c6231641-a0be-4256-9efa-25823e98d768");
        when(appointment.getPatientId()).thenReturn("a4e13022-1dd5-49e3-b766-c97cf2919ac2");
        when(appointment.getDoctorId()).thenReturn("1835e06e-128b-4b63-b542-792666fc8115");
        when(appointment.getFee()).thenReturn(new BigDecimal("800.00"));
        when(appointments.findAwaitingBills(any(), any())).thenReturn(List.of(appointment));
    }
}
