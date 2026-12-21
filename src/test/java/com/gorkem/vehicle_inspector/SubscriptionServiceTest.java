package com.gorkem.vehicle_inspector;

import com.gorkem.vehicle_inspector.entity.SubscriptionPlan;
import com.gorkem.vehicle_inspector.entity.User;
import com.gorkem.vehicle_inspector.repository.AnalysisUsageRepository;
import com.gorkem.vehicle_inspector.repository.VehicleRepository;
import com.gorkem.vehicle_inspector.service.SubscriptionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SubscriptionServiceTest {

    private static final Clock CLOCK = Clock.fixed(
            Instant.parse("2026-09-16T10:00:00Z"),
            ZoneId.of("Europe/Istanbul")
    );

    private static final LocalDateTime NOW =
            LocalDateTime.now(CLOCK);

    private static final LocalDateTime MONTH_START =
            LocalDateTime.of(
                    2026,
                    9,
                    1,
                    0,
                    0
            );

    private static final LocalDateTime NEXT_MONTH =
            LocalDateTime.of(
                    2026,
                    10,
                    1,
                    0,
                    0
            );

    @Mock
    private AnalysisUsageRepository usages;

    @Mock
    private VehicleRepository vehicles;

    @Mock
    private User user;

    private SubscriptionService service;

    @BeforeEach
    void setUp() {
        service = new SubscriptionService(
                usages,
                vehicles,
                CLOCK
        );

        lenient()
                .when(user.getId())
                .thenReturn(1L);
    }

    @Test
    void freePlanAlwaysRemainsFreeWithoutPlusTrialPromotion() {
        plan(SubscriptionPlan.FREE);
        org.junit.jupiter.api.Assertions.assertEquals(
                SubscriptionPlan.FREE, service.getEffectivePlan(user));
        org.junit.jupiter.api.Assertions.assertEquals(
                1, service.monthlyAnalysisLimit(SubscriptionPlan.FREE));
    }

    @Test
    void freeUserFirstMonthlyAnalysisIsAllowed() {
        plan(SubscriptionPlan.FREE);

        when(
                usages
                        .countByUser_IdAndStartedAtGreaterThanEqualAndStartedAtLessThan(
                                1L,
                                MONTH_START,
                                NEXT_MONTH
                        )
        ).thenReturn(0L);

        assertDoesNotThrow(
                () -> service
                        .validateMonthlyAnalysisLimit(
                                user,
                                NOW
                        )
        );
    }

    @Test
    void freeUserSecondMonthlyAnalysisIsBlocked() {
        plan(SubscriptionPlan.FREE);

        when(
                usages
                        .countByUser_IdAndStartedAtGreaterThanEqualAndStartedAtLessThan(
                                1L,
                                MONTH_START,
                                NEXT_MONTH
                        )
        ).thenReturn(1L);

        assertThrows(
                IllegalStateException.class,
                () -> service
                        .validateMonthlyAnalysisLimit(
                                user,
                                NOW
                        )
        );
    }

    @Test
    void previousMonthDoesNotAffectFreeUser() {
        plan(SubscriptionPlan.FREE);

        LocalDateTime october =
                LocalDateTime.of(
                        2026,
                        10,
                        3,
                        9,
                        0
                );

        when(
                usages
                        .countByUser_IdAndStartedAtGreaterThanEqualAndStartedAtLessThan(
                                1L,
                                LocalDateTime.of(
                                        2026,
                                        10,
                                        1,
                                        0,
                                        0
                                ),
                                LocalDateTime.of(
                                        2026,
                                        11,
                                        1,
                                        0,
                                        0
                                )
                        )
        ).thenReturn(0L);

        assertDoesNotThrow(
                () -> service
                        .validateMonthlyAnalysisLimit(
                                user,
                                october
                        )
        );
    }

    @Test
    void plusAllowsFiveAndBlocksSixthAnalysis() {
        plan(SubscriptionPlan.PLUS);

        when(
                usages
                        .countByUser_IdAndStartedAtGreaterThanEqualAndStartedAtLessThan(
                                1L,
                                MONTH_START,
                                NEXT_MONTH
                        )
        ).thenReturn(
                4L,
                5L
        );

        assertDoesNotThrow(
                () -> service
                        .validateMonthlyAnalysisLimit(
                                user,
                                NOW
                        )
        );

        assertThrows(
                IllegalStateException.class,
                () -> service
                        .validateMonthlyAnalysisLimit(
                                user,
                                NOW
                        )
        );
    }

    @Test
    void proAllowsTenAndBlocksEleventhAnalysis() {
        plan(SubscriptionPlan.PRO);

        when(
                usages
                        .countByUser_IdAndStartedAtGreaterThanEqualAndStartedAtLessThan(
                                1L,
                                MONTH_START,
                                NEXT_MONTH
                        )
        ).thenReturn(
                9L,
                10L
        );

        assertDoesNotThrow(
                () -> service
                        .validateMonthlyAnalysisLimit(
                                user,
                                NOW
                        )
        );

        assertThrows(
                IllegalStateException.class,
                () -> service
                        .validateMonthlyAnalysisLimit(
                                user,
                                NOW
                        )
        );
    }

    @Test
    void freeVehicleLimitIsOne() {
        plan(SubscriptionPlan.FREE);

        when(
                vehicles.countByUserIdAndArchivedFalse(
                        1L
                )
        ).thenReturn(1L);

        assertThrows(
                IllegalStateException.class,
                () -> service.validateVehicleLimit(
                        user
                )
        );
    }

    @Test
    void plusVehicleLimitIsThree() {
        plan(SubscriptionPlan.PLUS);

        when(
                vehicles.countByUserIdAndArchivedFalse(
                        1L
                )
        ).thenReturn(
                2L,
                3L
        );

        assertDoesNotThrow(
                () -> service.validateVehicleLimit(
                        user
                )
        );

        assertThrows(
                IllegalStateException.class,
                () -> service.validateVehicleLimit(
                        user
                )
        );
    }

    @Test
    void proVehicleLimitIsTen() {
        plan(SubscriptionPlan.PRO);

        when(
                vehicles.countByUserIdAndArchivedFalse(
                        1L
                )
        ).thenReturn(
                9L,
                10L
        );

        assertDoesNotThrow(
                () -> service.validateVehicleLimit(
                        user
                )
        );

        assertThrows(
                IllegalStateException.class,
                () -> service.validateVehicleLimit(
                        user
                )
        );
    }

    @Test
    void expiredPaidPlanUsesFreeLimits() {
        when(
                user.getSubscriptionPlan()
        ).thenReturn(
                SubscriptionPlan.PLUS
        );

        when(
                user.getSubscriptionExpiresAt()
        ).thenReturn(
                NOW.minusSeconds(1)
        );

        when(
                vehicles.countByUserIdAndArchivedFalse(
                        1L
                )
        ).thenReturn(1L);

        assertThrows(
                IllegalStateException.class,
                () -> service.validateVehicleLimit(
                        user
                )
        );
    }

    @Test
    void cancelledPaidPlanRemainsEffectiveOneSecondBeforePeriodEnd() {
        when(user.getSubscriptionPlan()).thenReturn(SubscriptionPlan.PRO);
        when(user.getSubscriptionExpiresAt()).thenReturn(NOW.plusSeconds(1));

        org.junit.jupiter.api.Assertions.assertEquals(
                SubscriptionPlan.PRO, service.getEffectivePlan(user));
    }

    @Test
    void cancelledPaidPlanExpiresAtExactPeriodBoundary() {
        when(user.getSubscriptionPlan()).thenReturn(SubscriptionPlan.PRO);
        when(user.getSubscriptionExpiresAt()).thenReturn(NOW);

        org.junit.jupiter.api.Assertions.assertEquals(
                SubscriptionPlan.FREE, service.getEffectivePlan(user));
    }

    @Test
    void expiredProPlanFallsBackToFreeMonthlyAnalysisLimit() {
        when(user.getSubscriptionPlan()).thenReturn(SubscriptionPlan.PRO);
        when(user.getSubscriptionExpiresAt()).thenReturn(NOW.minusSeconds(1));
        when(usages.countByUser_IdAndStartedAtGreaterThanEqualAndStartedAtLessThan(
                1L, MONTH_START, NEXT_MONTH)).thenReturn(1L);

        assertThrows(IllegalStateException.class,
                () -> service.validateMonthlyAnalysisLimit(user, NOW));
    }

    private void plan(
            SubscriptionPlan plan
    ) {
        when(
                user.getSubscriptionPlan()
        ).thenReturn(plan);

        if (plan != SubscriptionPlan.FREE) {
            when(
                    user.getSubscriptionExpiresAt()
            ).thenReturn(
                    NOW.plusMonths(1)
            );
        }
    }
}