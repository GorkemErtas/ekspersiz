package com.gorkem.vehicle_inspector.dto.response;

import com.gorkem.vehicle_inspector.entity.AiAssistantAccessStatus;
import java.time.LocalDateTime;

// remainingToday is the released wire name for the current wallet balance.
public record AiAssistantEntitlementResponse(
        AiAssistantAccessStatus status, boolean canAsk, int remainingToday, LocalDateTime lockedUntil
) {}
