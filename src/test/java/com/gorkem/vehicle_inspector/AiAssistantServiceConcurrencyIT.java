package com.gorkem.vehicle_inspector;

import com.gorkem.vehicle_inspector.entity.*;
import com.gorkem.vehicle_inspector.repository.*;
import com.gorkem.vehicle_inspector.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Clock;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Real Spring transaction/JPA integration test for reserveQuestion().
 * Explicit run: ./mvnw -Dtest=AiAssistantServiceConcurrencyIT test
 * Uses pgvector because the application's Flyway migrations require vector.
 */
@DataJpaTest
@Import({AiAssistantEntitlementService.class, AiAssistantServiceConcurrencyIT.ClockConfig.class})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers(disabledWithoutDocker = true)
class AiAssistantServiceConcurrencyIT {
    @Container
    static final PostgreSQLContainer<?> postgres =
            new PostgreSQLContainer<>(org.testcontainers.utility.DockerImageName
                    .parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"));

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "24");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @TestConfiguration
    static class ClockConfig {
        @Bean Clock clock() { return Clock.system(ZoneId.of("Europe/Istanbul")); }
    }

    @Autowired AiAssistantEntitlementService service;
    @Autowired UserRepository users;
    @Autowired AiAssistantQuotaReservationRepository reservations;
    @Autowired AiAssistantAccessRepository access;
    @MockitoBean UserLookup userLookup;
    @MockitoBean SubscriptionService subscriptions;
    // reserveQuestion exercises the retained quota path; the wallet bean is
    // required by the current service and has separate real-SQL tests.
    @MockitoBean CreditWalletService creditWallets;

    @Test
    void realServiceAllowsOnlyFiveProReservationsAcrossTwentyWorkers() throws Exception {
        User user = users.saveAndFlush(new User("Worker", "worker@example.com", "password"));
        access.saveAndFlush(new AiAssistantAccess(user, java.time.LocalDateTime.now()));
        when(userLookup.requireUser(user.getEmail())).thenReturn(user);
        when(subscriptions.getEffectivePlan(any(User.class))).thenReturn(SubscriptionPlan.PRO);

        ExecutorService pool = Executors.newFixedThreadPool(20);
        CountDownLatch ready = new CountDownLatch(20);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Boolean>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < 20; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    if (!start.await(20, TimeUnit.SECONDS))
                        throw new IllegalStateException("Concurrent workers did not start");
                    try {
                        service.reserveQuestion(user.getEmail());
                        return true;
                    } catch (IllegalStateException quotaReached) {
                        if (!quotaReached.getMessage().contains("kota")) throw quotaReached;
                        return false;
                    }
                }));
            }
            assertTrue(ready.await(20, TimeUnit.SECONDS));
            start.countDown();
            int accepted = 0;
            for (Future<Boolean> future : futures)
                if (future.get(90, TimeUnit.SECONDS)) accepted++;
            assertEquals(5, accepted);
            long active = reservations.countActive(
                    user.getId(), java.time.LocalDate.now(ZoneId.of("Europe/Istanbul")),
                    java.time.LocalDateTime.now(ZoneId.of("Europe/Istanbul")));
            assertEquals(5, active);
        } finally {
            start.countDown();
            pool.shutdownNow();
        }
    }
}
