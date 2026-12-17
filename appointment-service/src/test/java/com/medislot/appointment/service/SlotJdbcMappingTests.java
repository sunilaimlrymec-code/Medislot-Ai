package com.medislot.appointment.service;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TimeZone;
import java.util.UUID;
import com.medislot.appointment.dto.SchedulePublication;
import com.medislot.appointment.entity.Appointment;
import com.medislot.appointment.entity.AppointmentSlot;
import com.medislot.appointment.entity.DoctorSlotPublication;
import com.medislot.appointment.repository.AppointmentSlotRepository;
import com.medislot.appointment.repository.DoctorSlotPublicationRepository;
import jakarta.persistence.LockModeType;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.type.BasicType;
import org.hibernate.type.descriptor.WrapperOptions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.jpa.repository.Query;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SlotJdbcMappingTests {
    private static final String DOCTOR = "1835e06e-128b-4b63-b542-792666fc8115";
    private static final String SCHEDULE = "fec26c9d-6e73-4763-a8f6-630c77793089";

    @ParameterizedTest
    @ValueSource(strings = {"Asia/Kolkata", "UTC"})
    void preservesUtcFieldsInPublicationAndJdbcQueries(String zone) throws Exception {
        var previous = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone(zone));
        var registry = new StandardServiceRegistryBuilder()
                .applySetting("hibernate.dialect", "org.hibernate.dialect.MySQLDialect")
                .applySetting("hibernate.boot.allow_jdbc_metadata_access", false)
                .applySetting("hibernate.jdbc.time_zone", "UTC")
                .build();
        try {
            var start = LocalDateTime.parse("2026-12-25T03:30:00");
            var end = LocalDateTime.parse("2026-12-25T05:30:00");
            var metadata = new MetadataSources(registry).addAnnotatedClass(AppointmentSlot.class)
                    .addAnnotatedClass(Appointment.class).buildMetadata();
            var appointmentMapping = metadata.getEntityBinding(Appointment.class.getName());
            assertRoundTrip(appointmentMapping.getProperty("bookedAt").getType(), start);
            assertRoundTrip(appointmentMapping.getProperty("cancelledAt").getType(), end);
            var mapping = metadata.getEntityBinding(AppointmentSlot.class.getName());
            assertRoundTrip(mapping.getProperty("start").getType(), start);
            assertRoundTrip(mapping.getProperty("end").getType(), end);

            var slotStatements = new ArrayList<PreparedStatement>();
            var connection = mock(Connection.class, call -> {
                if (!call.getMethod().getName().equals("prepareStatement")) {
                    return RETURNS_DEFAULTS.answer(call);
                }
                var statement = mock(PreparedStatement.class);
                when(statement.executeQuery()).thenReturn(mock(ResultSet.class));
                if (call.<String>getArgument(0).contains("appointment_slots")) { slotStatements.add(statement); }
                return statement;
            });
            String hql = AppointmentSlotRepository.class.getMethod("lockAffected", String.class, String.class,
                    LocalDateTime.class, LocalDateTime.class).getAnnotation(Query.class).value();
            try (var factory = metadata.buildSessionFactory();
                 var session = factory.withOptions().connection(connection).openSession()) {
                var tx = session.beginTransaction();
                session.createSelectionQuery(AppointmentSlotRepository.class
                        .getMethod("hasActiveReservation", String.class).getAnnotation(Query.class).value(), Long.class);
                session.createSelectionQuery(AppointmentSlotRepository.class
                        .getMethod("available", String.class, LocalDateTime.class, LocalDateTime.class,
                                LocalDateTime.class, org.springframework.data.domain.Pageable.class)
                        .getAnnotation(Query.class).value(), AppointmentSlot.class);
                session.createSelectionQuery(hql, AppointmentSlot.class)
                        .setParameter("doctorId", DOCTOR)
                        .setParameter("scheduleId", SCHEDULE)
                        .setParameter("startsAt", start)
                        .setParameter("endsAt", end)
                        .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                        .getResultList();
                tx.rollback();
            }
            verify(slotStatements.getFirst()).setObject(anyInt(), eq(start), eq(Types.TIMESTAMP));
            verify(slotStatements.getFirst()).setObject(anyInt(), eq(end), eq(Types.TIMESTAMP));

            var receipts = mock(DoctorSlotPublicationRepository.class);
            when(receipts.lockByDoctor(DOCTOR)).thenReturn(Optional.of(new DoctorSlotPublication(DOCTOR)));
            var slots = mock(AppointmentSlotRepository.class);
            var approvedSlots = new ArrayList<AppointmentSlot>();
            for (var cursor = start; cursor.isBefore(end); cursor = cursor.plusMinutes(30)) {
                var slot = mock(AppointmentSlot.class);
                when(slot.getSourceScheduleId()).thenReturn(SCHEDULE);
                when(slot.getStart()).thenReturn(cursor);
                when(slot.getEnd()).thenReturn(cursor.plusMinutes(30));
                approvedSlots.add(slot);
            }
            when(slots.lockAffected(DOCTOR, SCHEDULE, start, end)).thenReturn(List.copyOf(approvedSlots));
            var command = new SchedulePublication(UUID.fromString(SCHEDULE), UUID.fromString(SCHEDULE), 1,
                    Instant.parse("2026-12-25T03:30:00Z"), Instant.parse("2026-12-25T05:30:00Z"), 30, true);
            assertTrue(new SlotPublicationService(receipts, slots).publish(DOCTOR, command).accepted());
            verify(slots).lockAffected(DOCTOR, SCHEDULE, start, end);
            verify(slots, never()).save(any());
        } finally {
            StandardServiceRegistryBuilder.destroy(registry);
            TimeZone.setDefault(previous);
        }
    }

    @SuppressWarnings("unchecked")
    private void assertRoundTrip(org.hibernate.type.Type mappedType, LocalDateTime value) throws Exception {
        var type = (BasicType<LocalDateTime>) mappedType;
        var statement = mock(PreparedStatement.class);
        var result = mock(ResultSet.class);
        var options = mock(WrapperOptions.class);
        when(options.getJdbcTimeZone()).thenReturn(TimeZone.getTimeZone("UTC"));
        when(result.getObject(1, LocalDateTime.class)).thenReturn(value);

        type.getJdbcValueBinder().bind(statement, value, 1, options);
        verify(statement).setObject(1, value, Types.TIMESTAMP);
        assertEquals(value, type.getJdbcValueExtractor().extract(result, 1, options));
        verify(result).getObject(1, LocalDateTime.class);
    }
}
