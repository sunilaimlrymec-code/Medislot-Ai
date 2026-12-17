package com.medislot.appointment.client;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;

import feign.RequestInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

@FeignClient(name = "appointmentBilling", url = "${BILLING_SERVICE_URL:http://localhost:8084}",
        configuration = BillingClient.Authentication.class)
public interface BillingClient {
    record BillRequest(String patientId, String doctorId, BigDecimal consultationFee, String currency) { }

    @PutMapping("/internal/v1/bills/{appointmentId}")
    void issue(@PathVariable("appointmentId") String appointmentId,
               @RequestBody BillRequest request);

    class Authentication {
        @Bean
        RequestInterceptor billingBearer(@Value("${APPOINTMENT_BILLING_TOKEN:}") String token) {
            if (token.getBytes(StandardCharsets.UTF_8).length < 32 || token.chars().anyMatch(Character::isWhitespace)) {
                throw new IllegalArgumentException("Configure the Appointment-to-Billing service token before enabling delivery.");
            }
            return request -> request.header("Authorization", "Bearer " + token);
        }
    }
}
