package com.gorkem.vehicle_inspector.client;

import java.util.List;

public record RevenueCatCustomer(
        List<RevenueCatSubscription> subscriptions,
        List<RevenueCatPurchase> purchases,
        String managementUrl,
        String originalAppUserId,
        java.time.Instant observedAt
) {
    public RevenueCatCustomer(List<RevenueCatSubscription> subscriptions, List<RevenueCatPurchase> purchases, String managementUrl, String originalAppUserId) {
        this(subscriptions,purchases,managementUrl,originalAppUserId,null);
    }
    public RevenueCatCustomer(List<RevenueCatSubscription> subscriptions, List<RevenueCatPurchase> purchases, String managementUrl) {
        this(subscriptions, purchases, managementUrl, null);
    }
}
