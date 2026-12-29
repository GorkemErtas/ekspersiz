package com.gorkem.vehicle_inspector;

import com.gorkem.vehicle_inspector.entity.User;
import com.gorkem.vehicle_inspector.service.*;
import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class AnalysisQuotaServiceTest {
    @Test
    void remainingUsesSpendableCreditsAfterDebt() {
        var user = new User("Owner", "owner@example.com", "password");
        var users = mock(UserLookup.class);
        var wallets = mock(CreditWalletService.class);
        when(users.requireUser(user.getEmail())).thenReturn(user);
        when(wallets.account(user)).thenReturn(new CreditWalletService.Account("user:1", true,
                Map.of("ANALYSIS", new CreditWalletService.Balance(5, 3, 2)), 0, 1));
        assertEquals(3, new AnalysisQuotaService(users, wallets).getQuota(user.getEmail()).remaining());
    }
}
