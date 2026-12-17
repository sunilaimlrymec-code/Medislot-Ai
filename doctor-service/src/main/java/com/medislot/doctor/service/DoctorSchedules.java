package com.medislot.doctor.service;

import java.util.List;
import java.util.UUID;
import com.medislot.doctor.client.AppointmentPublicationClient;
import com.medislot.doctor.dto.*;
import com.medislot.doctor.entity.*;
import com.medislot.doctor.exception.DoctorException;
import com.medislot.doctor.repository.*;
import feign.FeignException;
import feign.codec.DecodeException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class DoctorSchedules {
    private static final Logger LOG = LoggerFactory.getLogger(DoctorSchedules.class);
    private final DoctorRepository doctors;
    private final DoctorScheduleRepository schedules;
    private final PendingScheduleChangeRepository pending;
    private final AppointmentPublicationClient appointments;
    private final String publicationToken;
    private final TransactionTemplate transaction;

    public DoctorSchedules(DoctorRepository doctors, DoctorScheduleRepository schedules,
                           PendingScheduleChangeRepository pending, AppointmentPublicationClient appointments,
                           @Value("${DOCTOR_PUBLICATION_TOKEN:}") String publicationToken,
                           PlatformTransactionManager transactions) {
        this.doctors = doctors;
        this.schedules = schedules;
        this.pending = pending;
        this.appointments = appointments;
        this.publicationToken = publicationToken;
        transaction = new TransactionTemplate(transactions);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    public List<ScheduleView> list(String doctorId, String userId) {
        return transaction.execute(status -> {
            DoctorProfiles.owned(doctors.findByIdAndActiveTrue(doctorId)
                    .orElseThrow(DoctorException::notFound), userId);
            return schedules.listForDoctor(doctorId).stream()
                    .map(ScheduleView::from).toList();
        });
    }

    public ScheduleChange save(String doctorId, String userId, String scheduleId, ScheduleRequest request) {
        ScheduleWindow window = ScheduleRules.resolve(request);
        Publication command = transaction.execute(status -> {
            Doctor doctor = lockOwner(doctorId, userId);
            String id = scheduleId == null ? UUID.randomUUID().toString() : ownedSchedule(doctorId, scheduleId).getId();
            return stage(doctor, id, window);
        });
        return publish(doctorId, userId, command);
    }

    public ScheduleChange deactivate(String doctorId, String userId, String scheduleId) {
        Publication command = transaction.execute(status -> {
            Doctor doctor = lockOwner(doctorId, userId);
            return stage(doctor, scheduleId, ownedSchedule(doctorId, scheduleId).getWindow().deactivate());
        });
        return publish(doctorId, userId, command);
    }

    public ScheduleChange retry(String doctorId, String userId) {
        return retry(doctorId, userId, null);
    }

    public ScheduleChange retry(String doctorId, String userId, UUID expectedCommandId) {
        Publication command = transaction.execute(status -> {
            Doctor doctor = lockOwner(doctorId, userId);
            var change = pending.findById(doctorId).filter(PendingScheduleChange::isPending)
                    .orElseThrow(DoctorException::notFound);
            if (expectedCommandId != null && !expectedCommandId.toString().equals(change.getCommandId())) {
                throw DoctorException.conflict("PUBLICATION_COMMAND_CHANGED", "The pending publication changed.");
            }
            return change.publication(doctor.getScheduleRevision() + 1);
        });
        return publish(doctorId, userId, command);
    }

    private Publication stage(Doctor doctor, String id, ScheduleWindow window) {
        var change = pending.findById(doctor.getId()).orElseGet(() -> new PendingScheduleChange(doctor.getId()));
        if (change.isPending()) {
            throw DoctorException.conflict("PUBLICATION_PENDING", "Retry the pending publication before editing schedules.");
        }
        if (window.isActive() && !schedules.lockOverlaps(doctor.getId(), id, window.getStartsAt(), window.getEndsAt()).isEmpty()) {
            throw DoctorException.conflict("SCHEDULE_OVERLAP", "Schedule overlaps another active window.");
        }
        change.stage(id, window);
        pending.save(change);
        return change.publication(doctor.getScheduleRevision() + 1);
    }

    private ScheduleChange publish(String doctorId, String userId, Publication command) {
        if (publicationToken.length() < 32) {
            diagnostic("configuration_missing", command, 0);
            return waiting(command);
        }
        Publication.Decision decision;
        try {
            decision = appointments.publish(doctorId, command, "Bearer " + publicationToken);
        } catch (DecodeException exception) {
            diagnostic("response_mismatch", command, 0);
            return waiting(command);
        } catch (FeignException exception) {
            int status = exception.status();
            String event = status >= 400 && status <= 599 ? "http_error" : transportFailure(exception);
            diagnostic(event, command, "http_error".equals(event) ? status : 0);
            return waiting(command);
        }
        if (decision == null || !command.commandId().equals(decision.commandId())
                || decision.revision() != command.revision() || decision.accepted() == null) {
            diagnostic("response_mismatch", command, 0);
            return waiting(command);
        }
        ScheduleChange result;
        try {
            result = transaction.execute(status -> finish(doctorId, userId, command, decision));
        } catch (RuntimeException error) {
            diagnostic("finalization_failure", command, 0);
            throw error;
        }
        if (!decision.accepted()) {
            throw DoctorException.conflict("SLOT_CONFLICT", "Appointment Service could not change the published slots.");
        }
        return result;
    }

    private static String transportFailure(FeignException exception) {
        for (Throwable cause = exception.getCause(); cause != null; cause = cause.getCause()) {
            if (cause instanceof SocketTimeoutException || cause instanceof HttpTimeoutException) {
                return "timeout";
            }
        }
        return "connection_failure";
    }

    private static void diagnostic(String event, Publication command, int status) {
        LOG.warn("PHASE5_PUBLICATION doctor {} {} {} {}", event, command.commandId(), command.revision(), status);
    }

    private ScheduleChange finish(String doctorId, String userId, Publication command, Publication.Decision decision) {
        Doctor doctor = lockOwner(doctorId, userId);
        var change = pending.findById(doctorId).orElseThrow();
        if (!command.commandId().equals(change.getCommandId())) {
            // Another request finished this command while this request waited for the response.
            var current = schedules.findById(command.scheduleId()).map(ScheduleView::from).orElse(null);
            return new ScheduleChange(command.scheduleId(), "PUBLISHED", current);
        }
        ScheduleView view = null;
        if (decision.accepted()) {
            var existing = schedules.findById(command.scheduleId());
            var schedule = existing.orElseGet(() -> new DoctorSchedule(command.scheduleId(), doctor, change.getWindow()));
            schedule.replace(change.getWindow());
            if (existing.isEmpty()) {
                schedules.save(schedule);
            }
            view = ScheduleView.from(schedule);
        }
        doctor.recordScheduleDecision(command.revision());
        change.finish();
        return new ScheduleChange(command.scheduleId(), "PUBLISHED", view);
    }

    private ScheduleChange waiting(Publication command) {
        return new ScheduleChange(command.scheduleId(), "PENDING", null);
    }

    private Doctor lockOwner(String doctorId, String userId) {
        return DoctorProfiles.owned(doctors.lockById(doctorId).orElseThrow(DoctorException::notFound), userId);
    }

    private DoctorSchedule ownedSchedule(String doctorId, String id) {
        return schedules.findById(id).filter(schedule -> doctorId.equals(schedule.getDoctorId()))
                .orElseThrow(DoctorException::notFound);
    }
}
