package com.medislot.patient.exception;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class ApiExceptionHandler {
    @ExceptionHandler(ApiException.class)
    ProblemDetail handleApiException(ApiException exception) {
        return problem(exception.getStatus(), exception.getCode(), exception.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail handleValidation(MethodArgumentNotValidException exception) {
        var response = problem(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Request validation failed.");
        response.setProperty("fields", exception.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField()).distinct().sorted().toList());
        return response;
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ProblemDetail handleUnreadableRequest() {
        return problem(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Request body is invalid or has unknown fields.");
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ProblemDetail handleParameterType() {
        return problem(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "A request parameter is invalid.");
    }

    @ExceptionHandler(NoResourceFoundException.class)
    ProblemDetail handleNotFound() {
        return problem(HttpStatus.NOT_FOUND, "NOT_FOUND", "Resource was not found.");
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail handleUnexpected() {
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "An unexpected server error occurred.");
    }

    private ProblemDetail problem(HttpStatus status, String code, String detail) {
        var response = ProblemDetail.forStatusAndDetail(status, detail);
        response.setProperty("code", code);
        return response;
    }
}
