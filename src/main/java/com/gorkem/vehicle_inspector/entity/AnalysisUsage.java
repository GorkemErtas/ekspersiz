package com.gorkem.vehicle_inspector.entity;

import jakarta.persistence.*;

import java.time.LocalDateTime;

@Entity
@Table(
        name = "analysis_usages",
        indexes = {
                @Index(
                        name = "idx_analysis_usage_user_started",
                        columnList = "user_id, started_at"
                )
        }
)
public class AnalysisUsage {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(
            name = "user_id", nullable = false,
            foreignKey = @ForeignKey(
                    name = "fk_analysis_usage_user"
            )
    )
    private User user;

    @Column(
            name = "started_at",
            nullable = false
    )
    private LocalDateTime startedAt;

    protected AnalysisUsage() {
    }

    private AnalysisUsage(
            User user,
            LocalDateTime startedAt
    ) {
        this.user = user;
        this.startedAt = startedAt;
    }

    public static AnalysisUsage forUser(
            User user,
            LocalDateTime startedAt
    ) {
        return new AnalysisUsage(
                user,
                startedAt
        );
    }

    public Long getId() {
        return id;
    }

    public User getUser() {
        return user;
    }

    public LocalDateTime getStartedAt() {
        return startedAt;
    }
}