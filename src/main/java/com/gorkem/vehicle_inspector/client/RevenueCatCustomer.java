package com.gorkem.vehicle_inspector.client;

import java.time.Instant;
import java.util.List;

public record RevenueCatCustomer(List<RevenueCatPurchase> purchases, Instant observedAt) {}
