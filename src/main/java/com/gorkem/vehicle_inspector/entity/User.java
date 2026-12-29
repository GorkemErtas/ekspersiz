package com.gorkem.vehicle_inspector.entity;

import jakarta.persistence.*;

import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@org.hibernate.annotations.DynamicUpdate
@Table(
        name = "users",
        uniqueConstraints = {
                @UniqueConstraint(
                        name = "uk_users_email",
                        columnNames = "email"
                )
        }
)
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(
            name = "full_name",
            nullable = false,
            length = 100
    )
    private String fullName;

    @Column(
            nullable = false,
            length = 150
    )
    private String email;

    @Column(
            nullable = false,
            length = 100
    )
    private String password;

    @Column(name = "auth_version", nullable = false)
    private long authVersion;

    @Column(
            name = "billing_customer_id",
            unique = true,
            length = 36
    )
    private String billingCustomerId;

    @Column(
            name = "email_verified",
            nullable = false,
            columnDefinition = "boolean default true"
    )
    private boolean emailVerified;

    @Column(
            name = "email_verification_code_hash",
            length = 100
    )
    private String emailVerificationCodeHash;

    @Column(
            name = "email_verification_code_expires_at"
    )
    private LocalDateTime emailVerificationCodeExpiresAt;

    protected User() {
    }

    public User(
            String fullName,
            String email,
            String password
    ) {
        this.fullName = fullName;
        this.email = email;
        this.password = password;
        this.billingCustomerId = UUID.randomUUID().toString();
        this.emailVerified = false;
    }

    public Long getId() {
        return id;
    }

    public String getFullName() {
        return fullName;
    }

    public String getEmail() {
        return email;
    }

    public String getPassword() {
        return password;
    }

    public long getAuthVersion() {
        return authVersion;
    }

    public String getBillingCustomerId() {
        return billingCustomerId;
    }

    public String ensureBillingCustomerId() {
        if (billingCustomerId == null || billingCustomerId.isBlank()) {
            billingCustomerId = UUID.randomUUID().toString();
        }

        return billingCustomerId;
    }

    public boolean isEmailVerified() {
        return emailVerified;
    }

    public String getEmailVerificationCodeHash() {
        return emailVerificationCodeHash;
    }

    public LocalDateTime getEmailVerificationCodeExpiresAt() {
        return emailVerificationCodeExpiresAt;
    }

    public void setFullName(
            String fullName
    ) {
        this.fullName = fullName;
    }

    public void setEmail(
            String email
    ) {
        this.email = email;
    }

    public void setPassword(
            String password
    ) {
        this.password = password;
        this.authVersion++;
    }

    public void setEmailVerificationCode(
            String emailVerificationCodeHash,
            LocalDateTime emailVerificationCodeExpiresAt
    ) {
        this.emailVerificationCodeHash =
                emailVerificationCodeHash;
        this.emailVerificationCodeExpiresAt =
                emailVerificationCodeExpiresAt;
    }

    public void markEmailVerified() {
        this.emailVerified = true;
        this.emailVerificationCodeHash = null;
        this.emailVerificationCodeExpiresAt = null;
    }

    public boolean isEmailVerificationCodeExpired() {
        return emailVerificationCodeExpiresAt == null
                || emailVerificationCodeExpiresAt
                .isBefore(LocalDateTime.now());
    }
}
