package com.medislot.mcp.client;

import java.util.UUID;

import com.medislot.mcp.client.ToolResponses.*;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

@FeignClient(name = "mcpDoctor", url = "${DOCTOR_SERVICE_URL:http://127.0.0.1:8082}")
public interface DoctorClient {
    @GetMapping("/api/v1/doctors")
    Page<Doctor> search(@RequestHeader("Authorization") String bearer,
            @RequestParam(value = "specialization", required = false) String specialization,
            @RequestParam("page") int page, @RequestParam("size") int size);

    @GetMapping("/api/v1/doctors/{doctorId}")
    Doctor get(@RequestHeader("Authorization") String bearer, @PathVariable("doctorId") UUID doctorId);
}
