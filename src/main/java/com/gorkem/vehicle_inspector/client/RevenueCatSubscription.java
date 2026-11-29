package com.gorkem.vehicle_inspector.client;

import java.time.Instant;

public record RevenueCatSubscription(
        String productId,
        Instant purchasedAt,
        Instant expiresAt,
        Instant gracePeriodExpiresAt,
        boolean autoRenewing,
        boolean billingIssue,
        boolean refunded,
        boolean sandbox,
        String store,
        String storeTransactionId,
        String originalTransactionId
) {
    public RevenueCatSubscription(String productId, Instant purchasedAt, Instant expiresAt,
            Instant gracePeriodExpiresAt, boolean autoRenewing, boolean billingIssue,
            boolean refunded, boolean sandbox, String store) {
        this(productId, purchasedAt, expiresAt, gracePeriodExpiresAt, autoRenewing,
                billingIssue, refunded, sandbox, store, null, null);
    }

    public Instant accessEndsAt() {
        if (gracePeriodExpiresAt != null
                && (expiresAt == null || gracePeriodExpiresAt.isAfter(expiresAt))) {
            return gracePeriodExpiresAt;
        }

        return expiresAt;
    }
}
