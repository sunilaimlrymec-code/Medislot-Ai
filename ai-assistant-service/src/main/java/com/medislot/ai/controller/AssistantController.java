package com.medislot.ai.controller;

import com.medislot.ai.dto.AssistantMessage.Request;
import com.medislot.ai.dto.AssistantMessage.Response;
import com.medislot.ai.service.AppointmentAssistant;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/assistant")
public class AssistantController {
    private final AppointmentAssistant assistant;

    public AssistantController(AppointmentAssistant assistant) {
        this.assistant = assistant;
    }

    @PostMapping("/messages")
    Response message(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Request request) {
        return assistant.answer(jwt, request);
    }
}
