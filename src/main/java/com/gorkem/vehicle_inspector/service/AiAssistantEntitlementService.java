package com.gorkem.vehicle_inspector.service;

import com.gorkem.vehicle_inspector.dto.response.AiAssistantEntitlementResponse;
import com.gorkem.vehicle_inspector.entity.AiAssistantAccess;
import com.gorkem.vehicle_inspector.entity.AiAssistantAccessStatus;
import com.gorkem.vehicle_inspector.repository.AiAssistantAccessRepository;
import com.gorkem.vehicle_inspector.repository.AiAssistantDailyUsageRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;

@Service
public class AiAssistantEntitlementService {
    private static final int OUT_OF_SCOPE_LOCK_THRESHOLD = 3;
    private final AiAssistantAccessRepository accessRepository;
    private final AiAssistantDailyUsageRepository usageRepository;
    private final UserLookup userLookup;
    private final CreditWalletService wallets;
    private final Clock clock;

    public AiAssistantEntitlementService(AiAssistantAccessRepository accessRepository,
            AiAssistantDailyUsageRepository usageRepository, UserLookup userLookup,
            CreditWalletService wallets, Clock clock,
            @Value("${application.ai-assistant.usage-zone:Europe/Istanbul}") ZoneId usageZone) {
        this.accessRepository = accessRepository;
        this.usageRepository = usageRepository;
        this.userLookup = userLookup;
        this.wallets = wallets;
        this.clock = clock.withZone(usageZone);
    }

    @Transactional
    public AiAssistantEntitlementResponse status(String email) {
        var user = userLookup.requireUser(email);
        var balance = wallets.account(user).balances().get("ASSISTANT");
        var now = LocalDateTime.now(clock);
        var lockedUntil = accessRepository.findByUserId(user.getId())
                .map(AiAssistantAccess::getLockedUntil).filter(until -> until.isAfter(now)).orElse(null);
        int remaining = Math.toIntExact(balance.available());
        return new AiAssistantEntitlementResponse(
                lockedUntil == null ? AiAssistantAccessStatus.ACTIVE : AiAssistantAccessStatus.LOCKED,
                lockedUntil == null && remaining > 0, remaining, lockedUntil);
    }

    // This daily counter only enforces abuse protection. It never grants or consumes credits.
    @Transactional
    public void recordOutOfScope(String email) {
        var user = userLookup.requireUser(email);
        var now = LocalDateTime.now(clock);
        LocalDate date = now.toLocalDate();
        usageRepository.ensureDailyRow(user.getId(), date);
        var usage = usageRepository.findForUpdate(user.getId(), date).orElseThrow();
        usage.recordOutOfScope(now);
        if (usage.getOutOfScopeAttempts() >= OUT_OF_SCOPE_LOCK_THRESHOLD) {
            var access = accessRepository.findByUserId(user.getId())
                    .orElseGet(() -> accessRepository.save(new AiAssistantAccess(user, now)));
            access.lockUntil(now.plusHours(24), now);
        }
    }
}
