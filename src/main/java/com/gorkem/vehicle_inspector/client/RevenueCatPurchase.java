package com.gorkem.vehicle_inspector.client;

import java.time.Instant;

public record RevenueCatPurchase(
        String productId,
        String transactionId,
        Instant purchasedAt,
        boolean sandbox,
        String store,
        boolean refunded,
        Instant refundedAt,
        boolean refundStateKnown
) {
    public RevenueCatPurchase(String productId,String transactionId,Instant purchasedAt,boolean sandbox,String store,boolean refunded,Instant refundedAt) {
        this(productId,transactionId,purchasedAt,sandbox,store,refunded,refundedAt,true);
    }
    public RevenueCatPurchase(String productId,String transactionId,Instant purchasedAt,boolean sandbox,String store,boolean refunded) {
        this(productId,transactionId,purchasedAt,sandbox,store,refunded,null);
    }
    public RevenueCatPurchase(String productId,String transactionId,Instant purchasedAt,boolean sandbox,String store) {
        this(productId,transactionId,purchasedAt,sandbox,store,false,null,false);
    }
}
