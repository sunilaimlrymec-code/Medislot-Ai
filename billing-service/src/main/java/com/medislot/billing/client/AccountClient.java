package com.medislot.billing.client;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;

@FeignClient(name = "billingIdentity", url = "${PATIENT_SERVICE_URL:http://localhost:8081}")
public interface AccountClient {
    record AccountContext(String patientId) { }

    @GetMapping("/internal/v1/accounts/me")
    AccountContext activeAccount(@RequestHeader("Authorization") String bearer);
}
