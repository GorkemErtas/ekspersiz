package com.gorkem.vehicle_inspector;

import com.gorkem.vehicle_inspector.entity.*;
import com.gorkem.vehicle_inspector.repository.*;
import com.gorkem.vehicle_inspector.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AiAssistantStatusTest {
    private final Clock clock = Clock.fixed(Instant.parse("2026-09-01T22:00:00Z"), ZoneOffset.UTC);
    private final User user = new User("Owner", "owner@example.com", "password");
    private final UserLookup users = mock(UserLookup.class);
    private final AiAssistantAccessRepository access = mock(AiAssistantAccessRepository.class);
    private final AiAssistantDailyUsageRepository usage = mock(AiAssistantDailyUsageRepository.class);
    private final CreditWalletService wallets = mock(CreditWalletService.class);
    private final AiAssistantEntitlementService service =
            new AiAssistantEntitlementService(access, usage, users, wallets, clock, ZoneId.of("Europe/Istanbul"));

    AiAssistantStatusTest() {
        ReflectionTestUtils.setField(user, "id", 1L);
        when(users.requireUser(user.getEmail())).thenReturn(user);
    }

    private void balance(int available) {
        when(wallets.account(user)).thenReturn(new CreditWalletService.Account("user:1", true,
                Map.of("ASSISTANT", new CreditWalletService.Balance(available, available, 0)), 0, 1));
    }

    @Test
    void aNewAccountReceivesNoMonthlyAllowance() {
        balance(0);
        assertFalse(service.status(user.getEmail()).canAsk());
        balance(2);
        assertTrue(service.status(user.getEmail()).canAsk());
        assertEquals(2, service.status(user.getEmail()).remainingToday());
        verifyNoInteractions(usage);
    }

    @Test
    void outOfScopeLockSurvivesCreditPurchases() {
        balance(3);
        var now = LocalDateTime.of(2026, 9, 2, 1, 0);
        var entry = new AiAssistantAccess(user, now);
        var counter = new AiAssistantDailyUsage(user, now.toLocalDate(), now);
        when(access.findByUserId(1L)).thenReturn(Optional.of(entry));
        when(usage.findForUpdate(1L, now.toLocalDate())).thenReturn(Optional.of(counter));
        for (int i = 0; i < 3; i++) service.recordOutOfScope(user.getEmail());
        assertFalse(service.status(user.getEmail()).canAsk());
        assertEquals(now.plusHours(24), entry.getLockedUntil());
        assertEquals(3, service.status(user.getEmail()).remainingToday());
    }
}
