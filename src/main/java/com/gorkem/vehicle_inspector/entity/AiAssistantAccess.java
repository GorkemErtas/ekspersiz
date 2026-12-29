package com.gorkem.vehicle_inspector.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "ai_assistant_access")
public class AiAssistantAccess {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false, unique = true)
    private User user;
    @Column(name = "locked_until") private LocalDateTime lockedUntil;
    @Column(name = "created_at", nullable = false) private LocalDateTime createdAt;
    @Column(name = "updated_at", nullable = false) private LocalDateTime updatedAt;

    protected AiAssistantAccess() {}
    public AiAssistantAccess(User user, LocalDateTime now) {
        this.user = user; this.createdAt = now; this.updatedAt = now;
    }
    public void lockUntil(LocalDateTime until, LocalDateTime now) {
        lockedUntil = until;
        updatedAt = now;
    }

    public LocalDateTime getLockedUntil() { return lockedUntil; }
}
