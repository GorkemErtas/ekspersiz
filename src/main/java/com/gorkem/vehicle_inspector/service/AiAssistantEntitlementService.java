package com.gorkem.vehicle_inspector.service;

import com.gorkem.vehicle_inspector.dto.response.AiAssistantEntitlementResponse;
import com.gorkem.vehicle_inspector.exception.FreeAssistantQuotaExceededException;
import com.gorkem.vehicle_inspector.entity.*;
import com.gorkem.vehicle_inspector.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.core.JdbcTemplate;
import java.time.*;
import java.util.UUID;

@Service
public class AiAssistantEntitlementService {
    @Autowired
    private CreditWalletService creditWallets;
    public static final int FREE_MONTHLY_LIMIT = 3;
    public static final int OUT_OF_SCOPE_LOCK_THRESHOLD = 3;
    private final Duration reservationTtl;
    private final SubscriptionService subscriptions;
    private final JdbcTemplate jdbc;

    private final AiAssistantAccessRepository accessRepository;
    private final AiAssistantDailyUsageRepository usageRepository;
    private final AiAssistantQuotaReservationRepository reservationRepository;
    private final UserLookup userLookup;
    private final Clock clock;

    @Autowired
    public AiAssistantEntitlementService(AiAssistantAccessRepository accessRepository,
            AiAssistantDailyUsageRepository usageRepository,
            AiAssistantQuotaReservationRepository reservationRepository,
            UserLookup userLookup,
            SubscriptionService subscriptions,
            JdbcTemplate jdbc,
            @Value("${application.ai-assistant.usage-zone:Europe/Istanbul}") String usageZone,
            @Value("${application.ai-assistant.reservation-ttl:PT5M}") Duration reservationTtl) {
        this(accessRepository, usageRepository, reservationRepository,
                userLookup, subscriptions, jdbc, Clock.system(ZoneId.of(usageZone)), reservationTtl);
    }

    AiAssistantEntitlementService(AiAssistantAccessRepository accessRepository,
            AiAssistantDailyUsageRepository usageRepository,
            AiAssistantQuotaReservationRepository reservationRepository,
            UserLookup userLookup, Clock clock, Duration reservationTtl) {
        this(accessRepository, usageRepository, reservationRepository, userLookup, null, null, clock, reservationTtl);
    }

    public AiAssistantEntitlementService(AiAssistantAccessRepository accessRepository,
            AiAssistantDailyUsageRepository usageRepository,
            AiAssistantQuotaReservationRepository reservationRepository,
            UserLookup userLookup, SubscriptionService subscriptions,
            JdbcTemplate jdbc, Clock clock, Duration reservationTtl) {
        if (reservationTtl == null || reservationTtl.isZero() || reservationTtl.isNegative())
            throw new IllegalArgumentException("AI assistant reservation TTL must be positive.");
        this.accessRepository=accessRepository; this.usageRepository=usageRepository;
        this.reservationRepository=reservationRepository;
        this.userLookup=userLookup; this.clock=clock;
        this.reservationTtl=reservationTtl;
        this.subscriptions=subscriptions;
        this.jdbc=jdbc;
    }

    @Transactional
    public AiAssistantEntitlementResponse status(String email) {
        User user=userLookup.requireUser(email); LocalDateTime now=LocalDateTime.now(clock);
        AiAssistantAccess access=accessRepository.findByUserId(user.getId())
                .orElseGet(() -> accessRepository.save(new AiAssistantAccess(user, now)));
        access.refresh(now);
        return response(user, access, now);
    }

    @Transactional
    public void assertCanAsk(String email) {
        User user=userLookup.requireUser(email); LocalDateTime now=LocalDateTime.now(clock);
        assertAccess(user, now);
        if (isFreePlan(user)) {
            if (freeMonthlyCompleted(user) + freeMonthlyReservations(user, now) >= FREE_MONTHLY_LIMIT) {
                throw new FreeAssistantQuotaExceededException(
                        "Bu ayki 3 ücretsiz AI Asistan soru hakkınızı kullandınız. " +
                        "Devam etmek için abonelik planlarını inceleyin.");
            }
            return;
        }
        AiAssistantDailyUsage usage=findOrCreateUsageForUpdate(user);
        if (usage.getSuccessfulQuestions() + activeReservations(user, now) >= dailyLimit(user))
            throw new IllegalStateException("Bugünkü AI Asistan soru hakkınızı kullandınız.");
    }

    @Transactional
    public UUID reserveQuestion(String email) {
        User user=userLookup.requireUser(email); LocalDateTime now=LocalDateTime.now(clock);
        // Free quota is monthly. Serialize reservations across all dates and devices,
        // rather than locking only today's daily-usage row.
        boolean freePlan = isFreePlan(user);
        if (freePlan && jdbc != null) {
            jdbc.queryForObject("SELECT id FROM users WHERE id = ? FOR UPDATE",
                    Long.class, user.getId());
        }
        assertAccess(user, now);
        if (freePlan) {
            if (freeMonthlyCompleted(user) + freeMonthlyReservations(user, now) >= FREE_MONTHLY_LIMIT) {
                throw new FreeAssistantQuotaExceededException(
                        "Bu ayki 3 ücretsiz AI Asistan soru hakkınızı kullandınız. " +
                        "Devam etmek için abonelik planlarını inceleyin.");
            }
        } else {
            AiAssistantDailyUsage usage=findOrCreateUsageForUpdate(user);
            if (usage.getSuccessfulQuestions() + activeReservations(user, now) >= dailyLimit(user))
                throw new IllegalStateException("Günlük AI Asistan kotası doldu.");
        }
        UUID token=UUID.randomUUID();
        AiAssistantQuotaReservation reservation=new AiAssistantQuotaReservation(
                token, user, LocalDate.now(clock), now, now.plus(reservationTtl));
        if (freePlan) reservation.markFreeMonthly();
        reservationRepository.save(reservation);
        return token;
    }

    @Transactional
    public void completeReservedQuestion(String email, UUID token) {
        User user=userLookup.requireUser(email); LocalDateTime now=LocalDateTime.now(clock);
        AiAssistantQuotaReservation reservation=reservationRepository
                .findOwnedForUpdate(token, user.getId())
                .orElseThrow(() -> new IllegalStateException("AI quota reservation not found."));
        if (reservation.isFreeMonthly()) {
            // Completed reservations ARE the monthly Free ledger; do not
            // charge the paid plan's daily usage counter.
            reservation.complete(now);
        } else {
            AiAssistantDailyUsage usage=findOrCreateUsageForUpdate(user, reservation.getUsageDate());
            reservation.complete(now);
            usage.recordSuccessful(now);
        }
    }

    @Transactional
    public void releaseReservedQuestion(String email, UUID token) {
        User user=userLookup.requireUser(email); LocalDateTime now=LocalDateTime.now(clock);
        reservationRepository.findOwnedForUpdate(token, user.getId())
                .ifPresent(reservation -> reservation.release(now));
    }

    @Transactional
    public void recordOutOfScope(String email) {
        User user=userLookup.requireUser(email); LocalDateTime now=LocalDateTime.now(clock);
        AiAssistantDailyUsage usage=findOrCreateUsageForUpdate(user); usage.recordOutOfScope(now);
        if (usage.getOutOfScopeAttempts() >= OUT_OF_SCOPE_LOCK_THRESHOLD) {
            AiAssistantAccess access=accessRepository.findByUserId(user.getId()).orElseThrow();
            access.lockUntil(now.plusHours(24), now);
        }
    }

    private boolean isFreePlan(User user) {
        return subscriptions != null
                && subscriptions.getEffectivePlan(user) == SubscriptionPlan.FREE;
    }

    private LocalDate freeMonthStart() {
        return LocalDate.now(clock).withDayOfMonth(1);
    }

    private long freeMonthlyCompleted(User user) {
        LocalDate start = freeMonthStart();
        return reservationRepository.countFreeMonthlyCompleted(
                user.getId(), start, start.plusMonths(1));
    }

    private long freeMonthlyReservations(User user, LocalDateTime now) {
        LocalDate start = freeMonthStart();
        return reservationRepository.countFreeMonthlyReserved(
                user.getId(), start, start.plusMonths(1), now);
    }

    private int dailyLimit(User user) {
        return (subscriptions == null ? SubscriptionPlan.FREE : subscriptions.getEffectivePlan(user))
                .dailyAssistantQuestions();
    }

    private void assertAccess(User user, LocalDateTime now) {
        AiAssistantAccess access=accessRepository.findByUserId(user.getId())
                .orElseGet(() -> accessRepository.save(new AiAssistantAccess(user, now)));
        if (!hasAssistantAccess(user, access, now))
            throw new IllegalStateException("AI Asistan erişiminiz aktif değil.");
    }

    private boolean hasAssistantAccess(User user, AiAssistantAccess access, LocalDateTime now) {
        boolean existingAccess = access.canAsk(now);
        if (access.getLockedUntil() != null && access.getLockedUntil().isAfter(now)) {
            return false;
        }
        return subscriptions != null || existingAccess;
    }

    private AiAssistantAccessStatus assistantStatus(User user, AiAssistantAccess access, LocalDateTime now) {
        access.refresh(now);
        if (access.getLockedUntil() != null && access.getLockedUntil().isAfter(now)) {
            return AiAssistantAccessStatus.LOCKED;
        }
        return subscriptions != null
                ? AiAssistantAccessStatus.ACTIVE
                : AiAssistantAccessStatus.INACTIVE;
    }

    private AiAssistantDailyUsage findOrCreateUsageForUpdate(User user) {
        return findOrCreateUsageForUpdate(user, LocalDate.now(clock));
    }

    private AiAssistantDailyUsage findOrCreateUsageForUpdate(User user, LocalDate date) {
        usageRepository.ensureDailyRow(user.getId(), date);
        return usageRepository.findForUpdate(user.getId(), date).orElseThrow();
    }

    private int activeReservations(User user, LocalDateTime now) {
        return Math.toIntExact(reservationRepository.countActive(
                user.getId(), LocalDate.now(clock), now));
    }

    private AiAssistantEntitlementResponse response(User user, AiAssistantAccess access, LocalDateTime now) {
        if (creditWallets!=null) {
            var balance=creditWallets.account(user).balances().get("ASSISTANT");
            int available=Math.toIntExact(balance.available());
            boolean locked=access.getLockedUntil()!=null && access.getLockedUntil().isAfter(now);
            return new AiAssistantEntitlementResponse(locked?AiAssistantAccessStatus.LOCKED:AiAssistantAccessStatus.ACTIVE,
                    !locked && available>0,available,0,available,0,null,balance.periodEndsAt(),access.getLockedUntil(),"CREDITS");
        }
        AiAssistantDailyUsage usage=usageRepository
                .findByUserIdAndUsageDate(user.getId(), LocalDate.now(clock)).orElse(null);
        int used=usage == null ? 0 : usage.getSuccessfulQuestions();
        int reserved=activeReservations(user, now);
        int out=usage == null ? 0 : usage.getOutOfScopeAttempts();
        boolean freePlan = isFreePlan(user);
        int limit=dailyLimit(user);
        if (freePlan) {
            limit=FREE_MONTHLY_LIMIT;
            used=Math.toIntExact(freeMonthlyCompleted(user));
            reserved=Math.toIntExact(freeMonthlyReservations(user, now));
        }
        int remaining=Math.max(0, limit-used-reserved);
        return new AiAssistantEntitlementResponse(
                assistantStatus(user, access, now), hasAssistantAccess(user, access, now) && remaining > 0,
                limit, used, remaining, out, null,
                access.getSubscriptionExpiresAt(), access.getLockedUntil(),
                freePlan ? "MONTHLY" : "DAILY");
    }
}
