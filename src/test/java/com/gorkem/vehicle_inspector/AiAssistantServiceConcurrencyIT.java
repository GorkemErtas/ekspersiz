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
 * Real Spring transaction/JPA integration test for wallet reservations.
 * Explicit run: ./mvnw -Dtest=AiAssistantServiceConcurrencyIT test
 * Uses pgvector because the application's Flyway migrations require vector.
 */
@DataJpaTest
@Import({CreditWalletService.class, AiAssistantServiceConcurrencyIT.ClockConfig.class})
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
        @Bean com.gorkem.vehicle_inspector.service.billing.BillingSandboxPolicy sandbox() { return new com.gorkem.vehicle_inspector.service.billing.BillingSandboxPolicy(""); }
        @Bean Clock clock() { return Clock.system(ZoneId.of("Europe/Istanbul")); }
    }

    @Autowired CreditWalletService wallets;
    @Autowired UserRepository users;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

    @Test
    void onlyOneAssistantReservationCanHoldTheLastCreditAcrossTwentyWorkers() throws Exception {
        User user = users.saveAndFlush(new User("Worker", "worker@example.com", "password"));
        wallets.account(user);
        jdbc.update("UPDATE credit_wallets SET permanent=1 WHERE account_id=? AND resource='ASSISTANT'",
                "user:" + user.getId());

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
                        wallets.reserve(user, "ASSISTANT", UUID.randomUUID().toString(), "request");
                        return true;
                    } catch (IllegalStateException quotaReached) {
                        if (!quotaReached.getMessage().contains("Devam eden")) throw quotaReached;
                        return false;
                    }
                }));
            }
            assertTrue(ready.await(20, TimeUnit.SECONDS));
            start.countDown();
            int accepted = 0;
            for (Future<Boolean> future : futures)
                if (future.get(90, TimeUnit.SECONDS)) accepted++;
            assertEquals(1, accepted);
            assertEquals(0, wallets.account(user).balances().get("ASSISTANT").available());
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM credit_reservations WHERE user_id=? AND state='RESERVED'", Integer.class, user.getId()));
        } finally {
            start.countDown();
            pool.shutdownNow();
        }
    }
}
