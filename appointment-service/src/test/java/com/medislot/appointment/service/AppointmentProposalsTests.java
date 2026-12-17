package com.medislot.appointment.service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;

import com.medislot.appointment.dto.AppointmentView;
import com.medislot.appointment.entity.AppointmentProposal;
import com.medislot.appointment.entity.AppointmentProposal.Operation;
import com.medislot.appointment.repository.AppointmentProposalRepository;
import com.medislot.appointment.service.AppointmentIdentity.Caller;
import com.medislot.appointment.service.AppointmentIdentity.Role;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.server.ResponseStatusException;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:appointment-proposals;MODE=MySQL",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.flyway.enabled=false"
})
class AppointmentProposalsTests {
    private static final String USER = "098e27f4-793f-4620-9de4-a525f0e118d7";
    private static final String PATIENT = "a4e13022-1dd5-49e3-b766-c97cf2919ac2";
    private static final String OTHER_USER = "b1b788fa-7597-4bb0-a957-42ecc9ab98f7";
    private static final String APPOINTMENT = "62e3b002-e43b-4c9a-a19a-7a76496ae1d0";
    private static final String ORIGINAL_SLOT = "46fd1bb5-0552-4194-afb5-5a46f12661ca";
    private static final Caller OWNER = new Caller(USER, Role.PATIENT, PATIENT, null);

    @Autowired AppointmentProposals proposals;
    @Autowired AppointmentProposalRepository repository;
    @MockitoBean Appointments mutations;
    @MockitoBean JwtDecoder decoder;

    @Test
    void rejectsExpiredProposalsWithoutCallingTheMutation() {
        var id = store(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1));
        assertEquals(HttpStatus.CONFLICT, status(() -> proposals.confirm(OWNER, id)));
        verifyNoInteractions(mutations);
    }

    @Test
    void masksAnotherCallersProposalAndRejectsNonpatientRoles() {
        var id = store(LocalDateTime.now(ZoneOffset.UTC).plusMinutes(5));
        var other = new Caller(OTHER_USER, Role.PATIENT, PATIENT, null);
        var admin = new Caller(OTHER_USER, Role.ADMIN, null, null);
        assertEquals(HttpStatus.NOT_FOUND, status(() -> proposals.confirm(other, id)));
        assertEquals(HttpStatus.FORBIDDEN, status(() -> proposals.confirm(admin, id)));
        verifyNoInteractions(mutations);
    }

    @Test
    void rollsBackConsumptionWhenMutationFails() {
        var id = store(LocalDateTime.now(ZoneOffset.UTC).plusMinutes(5));
        when(mutations.cancel(OWNER, APPOINTMENT, ORIGINAL_SLOT))
                .thenThrow(new ResponseStatusException(HttpStatus.CONFLICT, "Appointment changed."));
        assertEquals(HttpStatus.CONFLICT, status(() -> proposals.confirm(OWNER, id)));
        assertNull(repository.findById(id).orElseThrow().getConsumedAt());
    }

    @Test
    void concurrentConfirmationWaitsForTheRowLockAndCannotApplyTheMutationTwice() throws Exception {
        var id = store(LocalDateTime.now(ZoneOffset.UTC).plusMinutes(5));
        var enteredMutation = new CountDownLatch(1);
        var secondStarted = new CountDownLatch(1);
        var releaseMutation = new CountDownLatch(1);
        var result = mock(AppointmentView.class);
        when(mutations.cancel(OWNER, APPOINTMENT, ORIGINAL_SLOT)).thenAnswer(call -> {
            enteredMutation.countDown();
            assertTrue(releaseMutation.await(5, SECONDS));
            return result;
        });

        try (var executor = Executors.newFixedThreadPool(2)) {
            try {
                var first = executor.submit(() -> proposals.confirm(OWNER, id));
                assertTrue(enteredMutation.await(5, SECONDS));
                var second = executor.submit(() -> {
                    secondStarted.countDown();
                    return status(() -> proposals.confirm(OWNER, id));
                });
                assertTrue(secondStarted.await(5, SECONDS));
                assertThrows(TimeoutException.class, () -> second.get(200, MILLISECONDS));
                releaseMutation.countDown();
                assertSame(result, first.get(5, SECONDS));
                assertEquals(HttpStatus.CONFLICT, second.get(5, SECONDS));
            } finally {
                releaseMutation.countDown();
            }
        }
        assertNotNull(repository.findById(id).orElseThrow().getConsumedAt());
        assertEquals(HttpStatus.CONFLICT, status(() -> proposals.confirm(OWNER, id)));
        verify(mutations, times(1)).cancel(OWNER, APPOINTMENT, ORIGINAL_SLOT);
    }

    private String store(LocalDateTime expiry) {
        var id = UUID.randomUUID().toString();
        repository.saveAndFlush(new AppointmentProposal(id, USER, PATIENT, Operation.CANCEL,
                APPOINTMENT, ORIGINAL_SLOT, null, null, expiry));
        return id;
    }

    private static Object status(org.junit.jupiter.api.function.Executable call) {
        return assertThrows(ResponseStatusException.class, call).getStatusCode();
    }
}
