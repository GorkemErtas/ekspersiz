package com.gorkem.vehicle_inspector.service;

import com.gorkem.vehicle_inspector.entity.SubscriptionPlan;
import com.gorkem.vehicle_inspector.entity.User;
import com.gorkem.vehicle_inspector.repository.VehicleRepository;
import com.gorkem.vehicle_inspector.entity.AnalysisUsage;
import com.gorkem.vehicle_inspector.repository.AnalysisUsageRepository;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.Clock;

@Service
public class SubscriptionService {
    @org.springframework.beans.factory.annotation.Autowired
    private CreditWalletService creditWallets;

    private final AnalysisUsageRepository analysisUsageRepository;
    private final VehicleRepository vehicleRepository;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public SubscriptionService(
            AnalysisUsageRepository analysisUsageRepository,
            VehicleRepository vehicleRepository,
            Clock clock
    ) {
        this.analysisUsageRepository = analysisUsageRepository;
        this.vehicleRepository = vehicleRepository;
        this.clock = clock;
    }

    public SubscriptionPlan getEffectivePlan(User user) {
        SubscriptionPlan plan = user.getSubscriptionPlan();
        if (plan == null || plan == SubscriptionPlan.FREE) {
            return SubscriptionPlan.FREE;
        }
        LocalDateTime expiresAt = user.getSubscriptionExpiresAt();
        return expiresAt != null && !expiresAt.isAfter(LocalDateTime.now(clock))
                ? SubscriptionPlan.FREE : plan;
    }

    public void validateMonthlyAnalysisLimit(
            User user,
            LocalDateTime analysisStartedAt
    ) {

        SubscriptionPlan plan =
                getEffectivePlan(user);

        int limit = monthlyAnalysisLimit(plan);

        LocalDateTime start = analysisStartedAt
                .toLocalDate()
                .withDayOfMonth(1)
                .atStartOfDay();

        LocalDateTime end = start.plusMonths(1);

        long used =
                analysisUsageRepository
                        .countByUser_IdAndStartedAtGreaterThanEqualAndStartedAtLessThan(
                                user.getId(),
                                start,
                                end
                        );

        if (used >= limit) {
            if (plan == SubscriptionPlan.FREE) {
                throw new IllegalStateException(
                        "Bu ayki ücretsiz analiz hakkınızı kullandınız."
                );
            }
            throw new IllegalStateException(
                    "Aylık analiz limitinize ulaştınız. "
                            + "Mevcut plan: "
                            + plan
                            + ", aylık limit: "
                            + limit
                            + "."
            );
        }
    }

    public void recordAnalysisUsage(
            User user,
            LocalDateTime startedAt
    ) {
        analysisUsageRepository.save(
                AnalysisUsage.forUser(
                        user,
                        startedAt
                )
        );
    }

    /** Return the active count checked under the wallet lock in the caller's transaction. */
    public long validateVehicleLimit(User user) {
        if (creditWallets != null) return creditWallets.validateSlots(user);

        SubscriptionPlan plan =
                getEffectivePlan(user);

        int limit = plan.vehicleSlots();

        long vehicleCount =
                vehicleRepository
                        .countByUserIdAndArchivedFalse(
                                user.getId()
                        );

        if (vehicleCount >= limit) {
            throw new IllegalStateException(
                    "Araç limitinize ulaştınız. "
                            + "Mevcut plan: "
                            + plan
                            + ", araç limiti: "
                            + limit
                            + "."
            );
        }
        return vehicleCount;
    }

    public int monthlyAnalysisLimit(SubscriptionPlan plan) {
        return plan.monthlyAnalyses();
    }
}
