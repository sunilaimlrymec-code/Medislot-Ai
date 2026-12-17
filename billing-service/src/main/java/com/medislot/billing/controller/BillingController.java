package com.medislot.billing.controller;

import java.util.UUID;

import com.medislot.billing.dto.*;
import com.medislot.billing.entity.Bill;
import com.medislot.billing.service.BillingIdentity;
import com.medislot.billing.service.Bills;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
public class BillingController {
    private final Bills bills;
    private final BillingIdentity identity;

    public BillingController(Bills bills, BillingIdentity identity) {
        this.bills = bills;
        this.identity = identity;
    }

    @GetMapping("/api/v1/bills/{id}")
    BillView get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return bills.get(identity.requireActive(jwt), id.toString());
    }

    @GetMapping("/api/v1/bills")
    PageView<BillView> history(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) Bill.Status status,
            @RequestParam(defaultValue = "0") @Min(0) @Max(10000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return bills.history(identity.requireActive(jwt), page, size, status);
    }

    @GetMapping("/api/v1/admin/bills")
    PageView<BillView> adminList(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(defaultValue = "0") @Min(0) @Max(10000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return bills.adminList(identity.requireActive(jwt), page, size);
    }

    @PostMapping("/api/v1/bills/{id}/payments")
    @ResponseStatus(HttpStatus.CREATED)
    BillView pay(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
                 @RequestHeader("Idempotency-Key") @Pattern(regexp = "[!-~]{1,128}") String key) {
        return bills.pay(identity.requireActive(jwt), id.toString(), key);
    }

    @PutMapping("/internal/v1/bills/{appointmentId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void issue(@PathVariable UUID appointmentId, @Valid @RequestBody BillRequest request) {
        bills.issue(appointmentId.toString(), request);
    }
}
