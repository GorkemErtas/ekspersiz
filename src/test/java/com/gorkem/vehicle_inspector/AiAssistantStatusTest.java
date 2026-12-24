package com.gorkem.vehicle_inspector;

import com.gorkem.vehicle_inspector.entity.*;
import com.gorkem.vehicle_inspector.repository.*;
import com.gorkem.vehicle_inspector.service.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AiAssistantStatusTest {
    @Mock AiAssistantAccessRepository accesses;
    @Mock AiAssistantDailyUsageRepository usages;
    @Mock AiAssistantQuotaReservationRepository reservations;
    @Mock UserLookup userLookup;
    @Mock SubscriptionService subscriptions;
    @Mock JdbcTemplate jdbc;

    private final Clock clock = Clock.fixed(Instant.parse("2026-10-08T09:00:00Z"),
            ZoneId.of("Europe/Istanbul"));

    @Test
    void statusDoesNotBulkUpdateExpiredReservations() {
        User user = new User("Owner", "status@example.com", "password");
        ReflectionTestUtils.setField(user, "id", 5L);
        AiAssistantAccess access = new AiAssistantAccess(user, LocalDateTime.now(clock));

        when(userLookup.requireUser("status@example.com")).thenReturn(user);
        when(accesses.findByUserId(5L)).thenReturn(Optional.of(access));
        when(subscriptions.getEffectivePlan(user)).thenReturn(SubscriptionPlan.PRO);

        AiAssistantEntitlementService service = new AiAssistantEntitlementService(
                accesses, usages, reservations, userLookup, subscriptions, jdbc,
                clock, Duration.ofMinutes(5));

        service.status("status@example.com");
        verify(reservations, never()).releaseExpired(any(LocalDateTime.class));
    }
}
