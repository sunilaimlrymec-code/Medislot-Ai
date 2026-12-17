package com.medislot.mcp.client;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;

@FeignClient(name = "patientSession", url = "${PATIENT_SERVICE_URL:http://127.0.0.1:8081}")
public interface PatientSessionClient {
    @GetMapping("/internal/v1/accounts/me")
    void verify(@RequestHeader("Authorization") String bearer);
}
