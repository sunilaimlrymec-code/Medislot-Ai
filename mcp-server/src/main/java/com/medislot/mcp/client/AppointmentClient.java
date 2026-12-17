package com.medislot.mcp.client;

import java.util.UUID;

import com.medislot.mcp.client.ToolResponses.*;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

@FeignClient(name = "mcpAppointment", url = "${APPOINTMENT_SERVICE_URL:http://127.0.0.1:8083}")
public interface AppointmentClient {
    @GetMapping("/api/v1/slots")
    Page<Slot> slots(@RequestHeader("Authorization") String bearer, @RequestParam("doctorId") UUID doctorId,
            @RequestParam("from") String from, @RequestParam("to") String to,
            @RequestParam("page") int page, @RequestParam("size") int size);

    @GetMapping("/api/v1/appointments")
    Page<Appointment> history(@RequestHeader("Authorization") String bearer,
            @RequestParam("page") int page, @RequestParam("size") int size);

    @PostMapping("/internal/v1/appointment-proposals")
    Proposal propose(@RequestHeader("Authorization") String bearer,
            @RequestHeader("X-Mcp-Proposal-Token") String token, @RequestBody ProposalRequest request);
}
