package com.medislot.mcp.client;

import java.util.UUID;

import com.medislot.mcp.client.ToolResponses.Bill;
import com.medislot.mcp.client.ToolResponses.Page;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

@FeignClient(name = "mcpBilling", url = "${BILLING_SERVICE_URL:http://127.0.0.1:8084}")
public interface BillingClient {
    @GetMapping("/api/v1/bills")
    Page<Bill> history(@RequestHeader("Authorization") String bearer,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam("page") int page, @RequestParam("size") int size);

    @GetMapping("/api/v1/bills/{id}")
    Bill get(@RequestHeader("Authorization") String bearer, @PathVariable("id") UUID id);
}
