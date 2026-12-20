package com.gorkem.vehicle_inspector;

import com.gorkem.vehicle_inspector.entity.User;
import com.gorkem.vehicle_inspector.exception.ResourceNotFoundException;
import com.gorkem.vehicle_inspector.repository.*;
import com.gorkem.vehicle_inspector.service.AccountDeletionService;
import com.gorkem.vehicle_inspector.service.FileStorageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AccountDeletionServiceTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private VehicleRepository vehicleRepository;

    @Mock
    private DamageInspectionRepository damageInspectionRepository;

    @Mock
    private MaintenanceRecordRepository maintenanceRecordRepository;

    @Mock
    private VehicleMileageRecordRepository mileageRecordRepository;

    @Mock
    private VehicleReminderRepository reminderRepository;

    @Mock
    private AppNotificationRepository notificationRepository;

    @Mock
    private DeviceTokenRepository deviceTokenRepository;

    @Mock
    private AnalysisUsageRepository analysisUsageRepository;

    @Mock
    private BillingSubscriptionRepository billingSubscriptionRepository;

    @Mock
    private PasswordResetCodeRepository passwordResetCodeRepository;

    @Mock
    private AiAssistantAccessRepository aiAssistantAccessRepository;

    @Mock
    private AiAssistantDailyUsageRepository aiAssistantDailyUsageRepository;

    @Mock
    private AiAssistantQuotaReservationRepository aiAssistantQuotaReservationRepository;

    @Mock
    private FileStorageService fileStorageService;

    private AccountDeletionService service;

    @BeforeEach
    void setUp() {
        service = new AccountDeletionService(
                userRepository,
                vehicleRepository,
                damageInspectionRepository,
                maintenanceRecordRepository,
                mileageRecordRepository,
                reminderRepository,
                notificationRepository,
                deviceTokenRepository,
                analysisUsageRepository,
                billingSubscriptionRepository,
                passwordResetCodeRepository,
                aiAssistantAccessRepository,
                aiAssistantDailyUsageRepository,
                aiAssistantQuotaReservationRepository,
                fileStorageService
        );
    }

    @Test
    void shouldRejectDeletionWhenUserDoesNotExist() {

        assertThrows(
                ResourceNotFoundException.class,
                () -> service.deleteAccount(
                        " MISSING@EXAMPLE.COM "
                )
        );

        verify(userRepository, never()).delete(any());
    }

    @Test
    void shouldDeletePersonalUserWithoutVehicles() {
        User user = mockUser(3L);

        when(userRepository.findByEmail("personal@example.com"))
                .thenReturn(Optional.of(user));


        when(vehicleRepository.findAllByUserId(3L))
                .thenReturn(List.of());

        service.deleteAccount(" PERSONAL@EXAMPLE.COM ");

        verify(notificationRepository)
                .deleteAllByUserId(3L);

        verify(deviceTokenRepository)
                .deleteAllByUserId(3L);

        verify(analysisUsageRepository)
                .deleteAllByUserId(3L);

        verify(billingSubscriptionRepository)
                .deleteByUserId(3L);


        verify(passwordResetCodeRepository)
                .deleteByUserId(3L);

        verify(aiAssistantQuotaReservationRepository)
                .deleteAllByUserId(3L);

        verify(aiAssistantDailyUsageRepository)
                .deleteAllByUserId(3L);

        verify(aiAssistantAccessRepository)
                .deleteAllByUserId(3L);

        verify(vehicleRepository)
                .deleteAll(List.of());

        verify(userRepository)
                .delete(user);

        verifyNoInteractions(fileStorageService);
    }

    private User mockUser(Long id) {
        User user = mock(User.class);

        when(user.getId())
                .thenReturn(id);

        return user;
    }
}