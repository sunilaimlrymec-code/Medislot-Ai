package com.medislot.appointment.controller;

import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

@RestControllerAdvice(assignableTypes = {AppointmentController.class, AppointmentProposalController.class})
public class AppointmentErrors {
    @ExceptionHandler(ResponseStatusException.class)
    ProblemDetail domain(ResponseStatusException error) {
        String code = switch (error.getStatusCode().value()) {
            case 400 -> "INVALID_INPUT";
            case 403 -> "FORBIDDEN";
            case 404 -> "NOT_FOUND";
            case 409 -> "APPOINTMENT_CONFLICT";
            case 503 -> "DEPENDENCY_UNAVAILABLE";
            default -> "INTERNAL_ERROR";
        };
        return problem(HttpStatus.valueOf(error.getStatusCode().value()), code, error.getReason());
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, MethodArgumentTypeMismatchException.class,
            HttpMessageNotReadableException.class, ServletRequestBindingException.class,
            HandlerMethodValidationException.class})
    ProblemDetail invalid() {
        return problem(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "The appointment request is invalid.");
    }

    @ExceptionHandler(ConcurrencyFailureException.class)
    ProblemDetail contention() {
        return problem(HttpStatus.CONFLICT, "APPOINTMENT_CONFLICT", "The request conflicted with a concurrent update.");
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    ProblemDetail integrity(DataIntegrityViolationException error) {
        if (error.getCause() instanceof ConstraintViolationException constraint
                && ("uq_appointments_reserved_slot".equals(constraint.getConstraintName())
                    || "appointments.uq_appointments_reserved_slot".equals(constraint.getConstraintName()))) {
            return problem(HttpStatus.CONFLICT, "APPOINTMENT_CONFLICT", "The slot is no longer available.");
        }
        return unexpected();
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail unexpected() {
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "An unexpected server error occurred.");
    }

    private ProblemDetail problem(HttpStatus status, String code, String detail) {
        var result = ProblemDetail.forStatusAndDetail(status, detail);
        result.setProperty("code", code);
        return result;
    }
}
