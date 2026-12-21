package com.gorkem.vehicle_inspector.service;

import com.gorkem.vehicle_inspector.service.billing.CreditCatalog;
import com.gorkem.vehicle_inspector.entity.*;
import com.gorkem.vehicle_inspector.exception.InsufficientAnalysisCreditException;
import com.gorkem.vehicle_inspector.exception.ResourceNotFoundException;
import com.gorkem.vehicle_inspector.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;

@Service
public class AnalysisCreditService {

    private final AnalysisCreditTransactionRepository credits;
    private final AnalysisUsageRepository usages;
    private final UserRepository users;
    private final SubscriptionService subscriptions;
    private final Clock clock;

    public AnalysisCreditService(
            AnalysisCreditTransactionRepository credits,
            AnalysisUsageRepository usages,
            UserRepository users,
            SubscriptionService subscriptions,
            Clock clock
    ) {
        this.credits = credits;
        this.usages = usages;
        this.users = users;
        this.subscriptions = subscriptions;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public long getBalance(User user) {
        return Math.max(0, credits.balanceByUserId(user.getId()));
    }

    @Transactional
    public void grantPurchase(
            User user,
            String productId,
            String transactionId
    ) {
        int amount = CreditCatalog.legacyQuantity(productId);
        if (amount == 0 || transactionId == null || transactionId.isBlank()
                || credits.existsByExternalTransactionId(transactionId)) {
            return;
        }

        User lockedUser = users.findByIdForUpdate(user.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Kullanıcı bulunamadı."));

        if (credits.existsByExternalTransactionId(transactionId)) {
            return;
        }

        credits.save(AnalysisCreditTransaction.purchase(
                lockedUser,
                amount,
                productId,
                transactionId,
                LocalDateTime.now(clock)
        ));
    }

    @Transactional
    public void revokePurchase(
            User user,
            String productId,
            String transactionId
    ) {
        int amount = CreditCatalog.legacyQuantity(productId);
        String refundId = transactionId == null ? null : "refund:" + transactionId;
        if (amount == 0 || refundId == null || transactionId.isBlank()
                || credits.existsByExternalTransactionId(refundId)) {
            return;
        }

        User lockedUser = users.findByIdForUpdate(user.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Kullanıcı bulunamadı."));

        if (!credits.existsByExternalTransactionId(transactionId)
                || credits.existsByExternalTransactionId(refundId)) {
            return;
        }

        credits.save(AnalysisCreditTransaction.refund(
                lockedUser,
                amount,
                productId,
                transactionId,
                LocalDateTime.now(clock)
        ));
    }

    @Transactional
    public void grantReportAccess(DamageInspection inspection, User user) {
        if (inspection.isReportAccessGranted()) {
            return;
        }

        LocalDateTime now = LocalDateTime.now(clock);
        User lockedUser = users.findByIdForUpdate(user.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Kullanıcı bulunamadı."));

        LocalDateTime start = now.toLocalDate().withDayOfMonth(1).atStartOfDay();
        long freeUsed = usages
                .countByUser_IdAndStartedAtGreaterThanEqualAndStartedAtLessThan(
                        lockedUser.getId(), start, start.plusMonths(1));

        SubscriptionPlan plan = subscriptions.getEffectivePlan(lockedUser);
        int monthlyLimit = subscriptions.monthlyAnalysisLimit(plan);
        if (freeUsed < monthlyLimit) {
            subscriptions.recordAnalysisUsage(lockedUser, now);
            inspection.grantReportAccess(ReportAccessSource.FREE_MONTHLY);
            return;
        }

        if (credits.balanceByUserId(lockedUser.getId()) <= 0) {
            throw new InsufficientAnalysisCreditException(
                    "Aylık detaylı AI analiz hakkınız doldu. Daha yüksek bir abonelik planına geçebilirsiniz."
            );
        }

        credits.save(AnalysisCreditTransaction.consume(
                lockedUser,
                inspection,
                now
        ));
        inspection.grantReportAccess(ReportAccessSource.PURCHASED_CREDIT);
    }
}
