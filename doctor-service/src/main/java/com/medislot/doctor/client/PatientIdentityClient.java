package com.medislot.doctor.client;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;

@FeignClient(name = "patientIdentity", url = "${PATIENT_SERVICE_URL:http://localhost:8081}")
public interface PatientIdentityClient {
    @GetMapping("/internal/v1/accounts/me")
    void verifyPatient(@RequestHeader("Authorization") String bearer);

    @GetMapping("/internal/v1/accounts/doctor")
    void verify(@RequestHeader("Authorization") String bearer,
                @RequestHeader("X-Doctor-Service-Token") String serviceToken);
}
