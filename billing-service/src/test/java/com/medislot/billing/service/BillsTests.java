package com.medislot.billing.service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

import com.medislot.billing.dto.BillRequest;
import com.medislot.billing.entity.Bill;
import com.medislot.billing.repository.BillRepository;
import com.medislot.billing.service.BillingIdentity.Caller;
import com.medislot.billing.service.BillingIdentity.Role;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BillsTests {
    private final BillRepository repository = mock(BillRepository.class);
    private final Bills bills = new Bills(repository);

    @Test
    void reusesTheAtomicInsertAndPreservesTheAppointmentFeeSnapshot() {
        var request = mock(BillRequest.class);
        var patient = mock(UUID.class);
        var doctor = mock(UUID.class);
        var fee = mock(BigDecimal.class);
        var existing = mock(Bill.class);
        String patientId = patient.toString();
        String doctorId = doctor.toString();
        when(request.patientId()).thenReturn(patient);
        when(request.doctorId()).thenReturn(doctor);
        when(request.consultationFee()).thenReturn(fee);
        when(existing.getPatientId()).thenReturn(patientId);
        when(existing.getDoctorId()).thenReturn(doctorId);
        when(existing.getConsultationFee()).thenReturn(fee);
        String id = mock(UUID.class).toString();
        when(repository.findByAppointmentId(id)).thenReturn(Optional.of(existing));

        bills.issue(id, request);
        bills.issue(id, request);

        verify(repository, times(2)).insertOnce(id, patientId, doctorId, fee);
        verify(repository, never()).save(any(Bill.class));

        var differentFee = mock(BigDecimal.class);
        when(request.consultationFee()).thenReturn(differentFee);
        when(differentFee.compareTo(fee)).thenReturn(1);
        assertEquals(HttpStatus.CONFLICT,
                assertThrows(ResponseStatusException.class, () -> bills.issue(id, request)).getStatusCode());
    }

    @Test
    void rejectsAHistoryRequestFromAnAdministratorAndAnAdminListRequestFromAPatient() {
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                () -> bills.adminList(new Caller(Role.PATIENT, null), 0, 20)).getStatusCode());
        assertEquals(HttpStatus.FORBIDDEN, assertThrows(ResponseStatusException.class,
                () -> bills.history(new Caller(Role.ADMIN, null), 0, 20, null)).getStatusCode());
        verifyNoInteractions(repository);
    }

    @Test
    void filtersWithinPatientHistoryBeforePaging() {
        var owner = "a4e13022-1dd5-49e3-b766-c97cf2919ac2";
        var caller = new Caller(Role.PATIENT, owner);
        when(repository.findByPatientIdAndStatus(eq(owner), eq(Bill.Status.PENDING), any()))
                .thenAnswer(call -> org.springframework.data.domain.Page.empty(call.getArgument(2)));
        var result = bills.history(caller, 1, 20, Bill.Status.PENDING);
        assertTrue(result.items().isEmpty());
        assertEquals(1, result.page());
    }

    @Test
    void concealsAnotherPatientsBillOnReadAndPayment() {
        var bill = mock(Bill.class);
        String id = mock(UUID.class).toString();
        String owner = mock(UUID.class).toString();
        when(bill.getPatientId()).thenReturn(owner);
        when(repository.findById(id)).thenReturn(Optional.of(bill));
        when(repository.lockById(id)).thenReturn(Optional.of(bill));
        var other = new Caller(Role.PATIENT, null);

        assertEquals(HttpStatus.NOT_FOUND,
                assertThrows(ResponseStatusException.class, () -> bills.get(other, id)).getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND,
                assertThrows(ResponseStatusException.class, () -> bills.pay(other, id, "")).getStatusCode());
        verify(bill, never()).pay(anyString(), any());
    }

    @Test
    void marksTheBillPaidOnceAndReplaysTheOriginalTimestamp() {
        var bill = mock(Bill.class, CALLS_REAL_METHODS);
        String id = mock(UUID.class).toString();
        String owner = mock(UUID.class).toString();
        ReflectionTestUtils.setField(bill, "patientId", owner);
        ReflectionTestUtils.setField(bill, "status", Bill.Status.PENDING);
        ReflectionTestUtils.setField(bill, "createdAt", LocalDateTime.MIN);
        when(repository.lockById(id)).thenReturn(Optional.of(bill));
        var caller = new Caller(Role.PATIENT, owner);

        // Exercise the service directly. Header format validation belongs to the controller.
        var paid = bills.pay(caller, id, "");
        assertEquals(Bill.Status.PAID, paid.status());
        assertNotNull(paid.paidAt());
        assertEquals("INR", paid.currency());
        assertEquals(paid, bills.pay(caller, id, ""));
        assertEquals(HttpStatus.CONFLICT, assertThrows(ResponseStatusException.class,
                () -> bills.pay(caller, id, " ")).getStatusCode());
        verify(repository).flush();
    }
}
