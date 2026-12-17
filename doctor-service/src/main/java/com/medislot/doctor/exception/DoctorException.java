package com.medislot.doctor.exception;

import org.springframework.http.HttpStatus;

public class DoctorException extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    public DoctorException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus getStatus() { return status; }
    public String getCode() { return code; }

    public static DoctorException invalid(String detail) {
        return new DoctorException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", detail);
    }

    public static DoctorException notFound() {
        return new DoctorException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Resource was not found.");
    }

    public static DoctorException forbidden() {
        return new DoctorException(HttpStatus.FORBIDDEN, "FORBIDDEN", "An active doctor account with ownership is required.");
    }

    public static DoctorException conflict(String code, String detail) {
        return new DoctorException(HttpStatus.CONFLICT, code, detail);
    }
}
