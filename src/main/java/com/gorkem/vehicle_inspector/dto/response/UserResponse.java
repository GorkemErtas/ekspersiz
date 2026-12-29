package com.gorkem.vehicle_inspector.dto.response;

import com.fasterxml.jackson.annotation.JsonProperty;

public record UserResponse(Long id, String fullName, String email) {
    // Required by the profile decoder in released mobile builds.
    @JsonProperty("subscriptionPlan")
    public String legacyPlan() { return "FREE"; }
}
