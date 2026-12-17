package com.medislot.appointment.controller;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

import com.medislot.appointment.dto.*;
import com.medislot.appointment.service.AppointmentIdentity;
import com.medislot.appointment.service.AppointmentProposals;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class AppointmentProposalController {
    private final AppointmentIdentity identity;
    private final AppointmentProposals proposals;
    private final byte[] proposalToken;

    public AppointmentProposalController(AppointmentIdentity identity, AppointmentProposals proposals,
            @Value("${MCP_APPOINTMENT_PROPOSAL_TOKEN:}") String token) {
        this.identity = identity;
        this.proposals = proposals;
        this.proposalToken = token.getBytes(StandardCharsets.UTF_8);
    }

    @PostMapping("/internal/v1/appointment-proposals")
    @ResponseStatus(HttpStatus.CREATED)
    ProposalView propose(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody ProposalRequest request,
            @RequestHeader(name = "X-Mcp-Proposal-Token", required = false) String token) {
        if (proposalToken.length < 32 || token == null
                || !MessageDigest.isEqual(proposalToken, token.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Proposal service authentication is required.");
        }
        return proposals.propose(identity.requireActive(jwt, false), request);
    }

    @PostMapping("/api/v1/appointment-proposals/{id}/confirm")
    AppointmentView confirm(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return proposals.confirm(identity.requireActive(jwt, false), id.toString());
    }
}
