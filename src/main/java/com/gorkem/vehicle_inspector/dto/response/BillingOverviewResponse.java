package com.gorkem.vehicle_inspector.dto.response;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

public record BillingOverviewResponse(BillingStatusResponse status) {
    @JsonProperty("plans")
    public List<?> legacyCatalog() { return List.of(); }
}
