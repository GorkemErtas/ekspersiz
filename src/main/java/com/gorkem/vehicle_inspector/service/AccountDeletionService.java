package com.gorkem.vehicle_inspector.service;

import com.gorkem.vehicle_inspector.entity.DamageInspection;
import com.gorkem.vehicle_inspector.entity.User;
import com.gorkem.vehicle_inspector.entity.Vehicle;
import com.gorkem.vehicle_inspector.exception.ResourceNotFoundException;
import com.gorkem.vehicle_inspector.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Service
public class AccountDeletionService {

    private final UserRepository userRepository;
    private final VehicleRepository vehicleRepository;
    private final DamageInspectionRepository damageInspectionRepository;
    private final MaintenanceRecordRepository maintenanceRecordRepository;
    private final VehicleMileageRecordRepository mileageRecordRepository;
    private final VehicleReminderRepository reminderRepository;
    private final AppNotificationRepository notificationRepository;
    private final DeviceTokenRepository deviceTokenRepository;
    private final AnalysisUsageRepository analysisUsageRepository;
    private final BillingSubscriptionRepository billingSubscriptionRepository;
    private final PasswordResetCodeRepository passwordResetCodeRepository;
    private final AiAssistantAccessRepository aiAssistantAccessRepository;
    private final AiAssistantDailyUsageRepository aiAssistantDailyUsageRepository;
    private final AiAssistantQuotaReservationRepository aiAssistantQuotaReservationRepository;
    private final FileStorageService fileStorageService;

    public AccountDeletionService(
            UserRepository userRepository,
            VehicleRepository vehicleRepository,
            DamageInspectionRepository damageInspectionRepository,
            MaintenanceRecordRepository maintenanceRecordRepository,
            VehicleMileageRecordRepository mileageRecordRepository,
            VehicleReminderRepository reminderRepository,
            AppNotificationRepository notificationRepository,
            DeviceTokenRepository deviceTokenRepository,
            AnalysisUsageRepository analysisUsageRepository,
            BillingSubscriptionRepository billingSubscriptionRepository,
            PasswordResetCodeRepository passwordResetCodeRepository,
            AiAssistantAccessRepository aiAssistantAccessRepository,
            AiAssistantDailyUsageRepository aiAssistantDailyUsageRepository,
            AiAssistantQuotaReservationRepository aiAssistantQuotaReservationRepository,
            FileStorageService fileStorageService
    ) {
        this.userRepository = userRepository;
        this.vehicleRepository = vehicleRepository;
        this.damageInspectionRepository = damageInspectionRepository;
        this.maintenanceRecordRepository = maintenanceRecordRepository;
        this.mileageRecordRepository = mileageRecordRepository;
        this.reminderRepository = reminderRepository;
        this.notificationRepository = notificationRepository;
        this.deviceTokenRepository = deviceTokenRepository;
        this.analysisUsageRepository = analysisUsageRepository;
        this.billingSubscriptionRepository = billingSubscriptionRepository;
        this.passwordResetCodeRepository = passwordResetCodeRepository;
        this.aiAssistantAccessRepository = aiAssistantAccessRepository;
        this.aiAssistantDailyUsageRepository = aiAssistantDailyUsageRepository;
        this.aiAssistantQuotaReservationRepository = aiAssistantQuotaReservationRepository;
        this.fileStorageService = fileStorageService;
    }

    @Transactional
    public void deleteAccount(String authenticatedEmail) {
        User user = userRepository
                .findByEmail(UserLookup.normalizeEmail(authenticatedEmail))
                .orElseThrow(() ->
                        new ResourceNotFoundException(
                                "Kullanıcı bulunamadı."
                        )
                );

        Long userId = user.getId();

        List<Vehicle> vehicles =
                vehicleRepository.findAllByUserId(userId);

        Set<String> imagePaths = new LinkedHashSet<>();

        /*
         * Bildirimler vehicle FK'si de taşıdığı için araçlardan önce silinir.
         */
        notificationRepository.deleteAllByUserId(userId);

        for (Vehicle vehicle : vehicles) {
            Long vehicleId = vehicle.getId();

            List<DamageInspection> inspections =
                    damageInspectionRepository
                            .findAllByVehicleIdOrderByCreatedAtDesc(
                                    vehicleId
                            );

            inspections.stream()
                    .flatMap(inspection -> java.util.stream.Stream.of(
                            inspection.getImagePath(), inspection.getContextImagePath()))
                    .filter(path ->
                            path != null && !path.isBlank()
                    )
                    .forEach(imagePaths::add);

            reminderRepository.deleteAllByVehicleId(vehicleId);
            maintenanceRecordRepository.deleteAllByVehicleId(vehicleId);
            mileageRecordRepository.deleteAllByVehicleId(vehicleId);

            /*
             * Entity cascade'i inspection altındaki detection,
             * recommendation ve report kayıtlarını temizler.
             */
            damageInspectionRepository.deleteAllByVehicleId(vehicleId);
        }

        vehicleRepository.deleteAll(vehicles);

        /*
         * Kullanıcıya doğrudan bağlı kişisel kayıtlar.
         */
        deviceTokenRepository.deleteAllByUserId(userId);
        analysisUsageRepository.deleteAllByUserId(userId);
        billingSubscriptionRepository.deleteByUserId(userId);
        passwordResetCodeRepository.deleteByUserId(userId);

        /*
         * AI assistant tables hold their own user FKs. Remove these rows
         * in the same transaction before deleting the parent user.
         */
        aiAssistantQuotaReservationRepository.deleteAllByUserId(userId);
        aiAssistantDailyUsageRepository.deleteAllByUserId(userId);
        aiAssistantAccessRepository.deleteAllByUserId(userId);

        userRepository.delete(user);

        registerImageDeletionAfterCommit(imagePaths);
    }

    private void registerImageDeletionAfterCommit(
            Set<String> imagePaths
    ) {
        if (imagePaths.isEmpty()) {
            return;
        }

        if (!TransactionSynchronizationManager
                .isSynchronizationActive()) {
            throw new IllegalStateException(
                    "Hesap silme işlemi aktif bir transaction gerektiriyor."
            );
        }

        TransactionSynchronizationManager
                .registerSynchronization(
                        new TransactionSynchronization() {
                            @Override
                            public void afterCompletion(int status) {
                                if (status
                                        != TransactionSynchronization.STATUS_COMMITTED) {
                                    return;
                                }

                                for (String imagePath : imagePaths) {
                                    deleteImageSafely(imagePath);
                                }
                            }
                        }
                );
    }

    private void deleteImageSafely(String imagePath) {
        try {
            fileStorageService.deleteStoredFile(imagePath);
        } catch (RuntimeException ignored) {
            /*
             * DB silme işlemi başarıyla tamamlandıktan sonra
             * dosya temizleme hatası hesabı geri getirmemeli.
             */
        }
    }
}
