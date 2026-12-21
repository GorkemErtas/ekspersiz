package com.gorkem.vehicle_inspector.entity;

public enum SubscriptionPlan {
    FREE(1, 1, 3),
    PLUS(3, 5, 3),
    PRO(10, 10, 5);

    private final int vehicleSlots;
    private final int monthlyAnalyses;
    private final int dailyAssistantQuestions;

    SubscriptionPlan(int vehicleSlots, int monthlyAnalyses, int dailyAssistantQuestions) {
        this.vehicleSlots = vehicleSlots;
        this.monthlyAnalyses = monthlyAnalyses;
        this.dailyAssistantQuestions = dailyAssistantQuestions;
    }

    public int vehicleSlots() { return vehicleSlots; }
    public int monthlyAnalyses() { return monthlyAnalyses; }
    public int dailyAssistantQuestions() { return dailyAssistantQuestions; }
}