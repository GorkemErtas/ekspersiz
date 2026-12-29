package com.gorkem.vehicle_inspector.dto.response;

import com.fasterxml.jackson.annotation.JsonProperty;

public record BillingStatusResponse(String billingCustomerId, String verificationStatus) {
    // Released clients expect a neutral plan marker for the credit account.
    @JsonProperty("currentPlan")
    public String legacyPlan() { return "FREE"; }
}
