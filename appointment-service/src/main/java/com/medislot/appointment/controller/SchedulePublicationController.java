package com.medislot.appointment.controller;

import java.util.UUID;
import com.medislot.appointment.dto.SchedulePublication;
import com.medislot.appointment.service.SlotPublicationService;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.TransactionException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class SchedulePublicationController {
    private static final Logger LOG = LoggerFactory.getLogger(SchedulePublicationController.class);
    private final SlotPublicationService publications;

    public SchedulePublicationController(SlotPublicationService publications) {
        this.publications = publications;
    }

    @PutMapping("/internal/v1/doctors/{doctorId}/schedule-publications")
    SchedulePublication.Decision publish(@PathVariable UUID doctorId, @Valid @RequestBody SchedulePublication command) {
        try {
            return publications.publish(doctorId.toString(), command);
        } catch (TransactionException error) {
            LOG.warn("PHASE5_PUBLICATION appointment transaction_failure {} {} 0",
                    command.commandId(), command.revision());
            throw error;
        }
    }

    @ExceptionHandler(ResponseStatusException.class)
    ProblemDetail rejected(ResponseStatusException error) {
        var result = ProblemDetail.forStatusAndDetail(error.getStatusCode(), error.getReason());
        result.setProperty("code", error.getStatusCode().value() == 409 ? "PUBLICATION_SEQUENCE" : "INVALID_INPUT");
        return result;
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, MethodArgumentTypeMismatchException.class,
            HttpMessageNotReadableException.class})
    ProblemDetail invalid() {
        var result = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Publication request is invalid.");
        result.setProperty("code", "INVALID_INPUT");
        return result;
    }

    @ExceptionHandler(PessimisticLockingFailureException.class)
    ProblemDetail locked() {
        var result = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, "Retry the publication.");
        result.setProperty("code", "PUBLICATION_RETRY");
        return result;
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail unexpected() {
        var result = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "An unexpected server error occurred.");
        result.setProperty("code", "INTERNAL_ERROR");
        return result;
    }
}
