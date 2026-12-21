package com.gorkem.vehicle_inspector.service;

import com.gorkem.vehicle_inspector.dto.response.AnalysisQuotaResponse;
import com.gorkem.vehicle_inspector.entity.SubscriptionPlan;
import com.gorkem.vehicle_inspector.entity.User;
import com.gorkem.vehicle_inspector.repository.AnalysisUsageRepository;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;

@Service
public class AnalysisQuotaService {
    @Autowired
    private CreditWalletService creditWallets;

    private final UserLookup userLookup;
    private final SubscriptionService subscriptions;
    private final AnalysisUsageRepository usages;
    private final Clock clock;
    private final AnalysisCreditService analysisCreditService;

    @Autowired
    public AnalysisQuotaService(
            UserLookup userLookup,
            SubscriptionService subscriptions,
            AnalysisUsageRepository usages,
            Clock clock,
            AnalysisCreditService analysisCreditService
    ) {
        this.userLookup = userLookup;
        this.subscriptions = subscriptions;
        this.usages = usages;
        this.clock = clock;
        this.analysisCreditService = analysisCreditService;
    }

    public AnalysisQuotaService(
            UserLookup userLookup,
            SubscriptionService subscriptions,
            AnalysisUsageRepository usages,
            Clock clock
    ) {
        this(userLookup, subscriptions, usages, clock, null);
    }

    @Transactional
    public AnalysisQuotaResponse getQuota(String email) {
        User user = userLookup.requireUser(email);
        if (creditWallets != null) {
            var balance=creditWallets.account(user).balances().get("ANALYSIS");
            return new AnalysisQuotaResponse(subscriptions.getEffectivePlan(user),
                    0, Math.toIntExact(balance.available()), balance.available(), balance.periodic(), balance.permanent());
        }
        LocalDateTime start = monthStart();
        LocalDateTime end = start.plusMonths(1);

        SubscriptionPlan plan = subscriptions.getEffectivePlan(user);
        int limit = subscriptions.monthlyAnalysisLimit(plan);
        long used = usages.countByUser_IdAndStartedAtGreaterThanEqualAndStartedAtLessThan(
                user.getId(), start, end);
        long monthlyRemaining = Math.max(0, limit - used);
        long legacyCredits = analysisCreditService == null
                ? 0 : analysisCreditService.getBalance(user);

        return new AnalysisQuotaResponse(
                plan,
                used,
                limit,
                monthlyRemaining + legacyCredits,
                monthlyRemaining,
                legacyCredits
        );
    }

    private LocalDateTime monthStart() {
        return LocalDate.now(clock)
                .withDayOfMonth(1)
                .atStartOfDay();
    }
}
