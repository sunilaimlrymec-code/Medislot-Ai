package com.medislot.ai.controller;

import com.medislot.ai.service.AssistantFailure;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice(assignableTypes = AssistantController.class)
public class AssistantErrors {
    @ExceptionHandler(AssistantFailure.class)
    ProblemDetail assistant(AssistantFailure failure) {
        return problem(failure.status(), failure.code(), failure.getMessage());
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    ProblemDetail invalid() {
        return problem(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Provide a message of up to 1,000 characters and an optional conversation UUID.");
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail unexpected() {
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "The assistant could not complete the request.");
    }

    private static ProblemDetail problem(HttpStatus status, String code, String detail) {
        var problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setProperty("code", code);
        return problem;
    }
}
