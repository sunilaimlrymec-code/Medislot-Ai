package com.medislot.doctor.service;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.TimeZone;
import com.medislot.doctor.dto.ScheduleRequest;
import com.medislot.doctor.entity.Doctor;
import com.medislot.doctor.entity.DoctorSchedule;
import com.medislot.doctor.entity.PendingScheduleChange;
import com.medislot.doctor.repository.DoctorScheduleRepository;
import jakarta.persistence.LockModeType;
import org.hibernate.boot.MetadataSources;
import org.hibernate.boot.registry.StandardServiceRegistryBuilder;
import org.hibernate.mapping.PersistentClass;
import org.hibernate.type.BasicType;
import org.hibernate.type.descriptor.WrapperOptions;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.jpa.repository.Query;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ScheduleJdbcMappingTests {
    private static final String DOCTOR = "1835e06e-128b-4b63-b542-792666fc8115";
    private static final String SCHEDULE = "fec26c9d-6e73-4763-a8f6-630c77793089";

    @ParameterizedTest
    @ValueSource(strings = {"Asia/Kolkata", "UTC"})
    void bindsAndReadsApprovedScheduleFieldsWithoutASecondConversion(String zone) throws Exception {
        var previous = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone(zone));
        var registry = new StandardServiceRegistryBuilder()
                .applySetting("hibernate.dialect", "org.hibernate.dialect.MySQLDialect")
                .applySetting("hibernate.boot.allow_jdbc_metadata_access", false)
                .applySetting("hibernate.jdbc.time_zone", "UTC")
                .build();
        try {
            var metadata = new MetadataSources(registry).addAnnotatedClass(Doctor.class)
                    .addAnnotatedClass(DoctorSchedule.class).addAnnotatedClass(PendingScheduleChange.class)
                    .buildMetadata();
            var date = LocalDate.of(2026, 12, 25);
            var window = ScheduleRules.resolve(new ScheduleRequest(date, LocalTime.of(9, 0),
                    LocalTime.of(11, 0), "Asia/Kolkata", 30));
            assertEquals(date.atTime(3, 30), window.getStartsAt());
            assertEquals(date.atTime(5, 30), window.getEndsAt());

            for (var entity : new Class<?>[] {DoctorSchedule.class, PendingScheduleChange.class}) {
                var mapping = metadata.getEntityBinding(entity.getName());
                assertRoundTrip(mapping, "startTime", LocalTime.class, window.getStartTime(), Types.TIME);
                assertRoundTrip(mapping, "endTime", LocalTime.class, window.getEndTime(), Types.TIME);
                assertRoundTrip(mapping, "startsAt", LocalDateTime.class, window.getStartsAt(), Types.TIMESTAMP);
                assertRoundTrip(mapping, "endsAt", LocalDateTime.class, window.getEndsAt(), Types.TIMESTAMP);
            }

            var overlapStatements = new ArrayList<PreparedStatement>();
            var connection = mock(Connection.class, call -> {
                if (!call.getMethod().getName().equals("prepareStatement")) {
                    return RETURNS_DEFAULTS.answer(call);
                }
                var statement = mock(PreparedStatement.class);
                when(statement.executeQuery()).thenReturn(mock(ResultSet.class));
                if (call.<String>getArgument(0).contains("doctor_schedules")) { overlapStatements.add(statement); }
                return statement;
            });
            String hql = DoctorScheduleRepository.class.getMethod("lockOverlaps", String.class, String.class,
                    LocalDateTime.class, LocalDateTime.class).getAnnotation(Query.class).value();
            try (var factory = metadata.buildSessionFactory();
                 var session = factory.withOptions().connection(connection).openSession()) {
                var tx = session.beginTransaction();
                session.createSelectionQuery(hql, DoctorSchedule.class)
                        .setParameter("doctorId", DOCTOR)
                        .setParameter("scheduleId", SCHEDULE)
                        .setParameter("startsAt", window.getStartsAt())
                        .setParameter("endsAt", window.getEndsAt())
                        .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                        .getResultList();
                tx.rollback();
            }
            verify(overlapStatements.getFirst()).setObject(anyInt(), eq(window.getStartsAt()), eq(Types.TIMESTAMP));
            verify(overlapStatements.getFirst()).setObject(anyInt(), eq(window.getEndsAt()), eq(Types.TIMESTAMP));
        } finally {
            StandardServiceRegistryBuilder.destroy(registry);
            TimeZone.setDefault(previous);
        }
    }

    @SuppressWarnings("unchecked")
    private <T> void assertRoundTrip(PersistentClass mapping, String field, Class<T> fieldType,
                                     T value, int sqlType) throws Exception {
        var type = (BasicType<T>) mapping.getRecursiveProperty("window." + field).getType();
        var statement = mock(PreparedStatement.class);
        var result = mock(ResultSet.class);
        var options = mock(WrapperOptions.class);
        when(options.getJdbcTimeZone()).thenReturn(TimeZone.getTimeZone("UTC"));
        when(result.getObject(1, fieldType)).thenReturn(value);

        type.getJdbcValueBinder().bind(statement, value, 1, options);
        verify(statement).setObject(1, value, sqlType);
        assertEquals(value, type.getJdbcValueExtractor().extract(result, 1, options));
        verify(result).getObject(1, fieldType);
    }
}
