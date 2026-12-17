package com.medislot.ai.service;

import org.springframework.http.HttpStatus;

public final class AssistantFailure extends RuntimeException {
    private final HttpStatus status;
    private final String code;

    public AssistantFailure(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public HttpStatus status() { return status; }
    public String code() { return code; }
}
