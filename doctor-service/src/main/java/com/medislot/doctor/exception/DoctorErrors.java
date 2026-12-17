package com.medislot.doctor.exception;

import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

@RestControllerAdvice
public class DoctorErrors {
    @ExceptionHandler(DoctorException.class)
    ProblemDetail doctorError(DoctorException exception) {
        return problem(exception.getStatus(), exception.getCode(), exception.getMessage());
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HandlerMethodValidationException.class,
            MethodArgumentTypeMismatchException.class, HttpMessageNotReadableException.class})
    ProblemDetail invalidRequest() {
        return doctorError(DoctorException.invalid("Request body or parameters are invalid."));
    }

    @ExceptionHandler(PessimisticLockingFailureException.class)
    ProblemDetail lockConflict() {
        return doctorError(DoctorException.conflict("CONCURRENT_CHANGE", "Retry the schedule operation."));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ProblemDetail notFound() { return doctorError(DoctorException.notFound()); }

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
