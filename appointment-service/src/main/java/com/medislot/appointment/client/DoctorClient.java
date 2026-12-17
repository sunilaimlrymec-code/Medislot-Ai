package com.medislot.appointment.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

@FeignClient(name = "appointmentDoctor", url = "${DOCTOR_SERVICE_URL:http://localhost:8082}")
public interface DoctorClient {
    record DoctorContext(String doctorId) { }
    @JsonIgnoreProperties(ignoreUnknown = true)
    record DoctorFee(String consultationFee, String currency) { }

    @GetMapping("/internal/v1/doctors/me")
    DoctorContext ownProfile(@RequestHeader("Authorization") String bearer);

    @GetMapping("/api/v1/doctors/{doctorId}")
    DoctorFee fee(@PathVariable("doctorId") String doctorId, @RequestHeader("Authorization") String bearer);
}
