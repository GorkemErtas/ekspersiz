package com.gorkem.vehicle_inspector.service;

import com.gorkem.vehicle_inspector.dto.request.CreateVehicleRequest;
import com.gorkem.vehicle_inspector.dto.request.UpdateVehicleRequest;
import com.gorkem.vehicle_inspector.dto.response.VehicleResponse;
import com.gorkem.vehicle_inspector.entity.User;
import com.gorkem.vehicle_inspector.entity.Vehicle;
import com.gorkem.vehicle_inspector.exception.DuplicateResourceException;
import com.gorkem.vehicle_inspector.mapper.VehicleMapper;
import com.gorkem.vehicle_inspector.repository.VehicleRepository;
import com.gorkem.vehicle_inspector.repository.VehicleMileageRecordRepository;
import com.gorkem.vehicle_inspector.entity.VehicleMileageRecord;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.time.Clock;
import java.time.LocalDateTime;

@Service
public class VehicleService {

    private final VehicleRepository vehicleRepository;
    private final VehicleAccessService vehicleAccess;
    private final SubscriptionService subscriptionService;
    private final UserLookup userLookup;
    private final VehicleTrackingInitializer trackingInitializer;
    private final VehicleMileageRecordRepository mileageRecords;
    private final Clock clock;

    public VehicleService(
            VehicleRepository vehicleRepository,
            VehicleAccessService vehicleAccess,
            SubscriptionService subscriptionService,
            UserLookup userLookup,
            VehicleTrackingInitializer trackingInitializer,
            VehicleMileageRecordRepository mileageRecords,
            Clock clock
    ) {
        this.vehicleRepository = vehicleRepository;
        this.vehicleAccess = vehicleAccess;
        this.subscriptionService = subscriptionService;
        this.userLookup = userLookup;
        this.trackingInitializer = trackingInitializer;
        this.mileageRecords = mileageRecords;
        this.clock = clock;
    }

    @Transactional
    public VehicleResponse createVehicle(
            CreateVehicleRequest request,
            String authenticatedEmail
    ) {
        User user =
                userLookup.requireUser(
                        authenticatedEmail
                );

        String normalizedPlate =
                normalizePlate(request.getPlate());

        if (vehicleRepository.existsByPlate(normalizedPlate)) {
            throw new DuplicateResourceException(
                    "Bu plakaya ait araç zaten kayıtlı: "
                            + normalizedPlate
            );
        }

        long activeCount = subscriptionService.validateVehicleLimit(user);
        Vehicle vehicle = VehicleMapper.toEntity(request, user);
        vehicle.setPrimaryVehicle(activeCount == 0);

        vehicle.initializeCreatedAt(LocalDateTime.now(clock));
        Vehicle savedVehicle = vehicleRepository.save(vehicle);
        trackingInitializer.initialize(savedVehicle, user, request.getTracking());
        return VehicleMapper.toResponse(savedVehicle);
    }

    @Transactional(readOnly = true)
    public List<VehicleResponse> getMyVehicles(
            String authenticatedEmail
    ) {
        User user =
                userLookup.requireUser(
                        authenticatedEmail
                );

        List<Vehicle> vehicles = vehicleRepository.findAllByUserIdAndArchivedFalseOrderByIdDesc(user.getId());

        return vehicles.stream()
                .map(VehicleMapper::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public VehicleResponse getMyVehicleById(
            Long id,
            String authenticatedEmail
    ) {
        User user =
                userLookup.requireUser(
                        authenticatedEmail
                );

        return VehicleMapper.toResponse(
                vehicleAccess.requireActiveVehicle(id, user)
        );
    }

    @Transactional
    public VehicleResponse updateVehicle(
            Long id,
            UpdateVehicleRequest request,
            String authenticatedEmail
    ) {
        User user =
                userLookup.requireUser(
                        authenticatedEmail
                );

        Vehicle vehicle =
                vehicleAccess.requireActiveVehicle(id, user);

        String normalizedPlate = normalizePlate(request.getPlate());

        if (vehicleRepository.existsByPlateAndIdNot(normalizedPlate, id)) {
            throw new DuplicateResourceException(
                    "Bu plaka başka bir araç tarafından kullanılıyor: " + normalizedPlate
            );
        }

        Integer previousMileage = vehicle.getMileage();
        VehicleMapper.updateEntity(vehicle, request);
        if (!previousMileage.equals(request.getMileage())) {
            mileageRecords.save(new VehicleMileageRecord(vehicle, user, previousMileage,
                    request.getMileage(), LocalDateTime.now(clock)));
        }
        return VehicleMapper.toResponse(vehicleRepository.save(vehicle));
    }

    @Transactional
    public VehicleResponse setPrimaryVehicle(
            Long id,
            String authenticatedEmail
    ) {
        User user =
                userLookup.requireUser(
                        authenticatedEmail
                );

        Vehicle selectedVehicle =
                vehicleAccess.requireActiveVehicle(id, user);

        vehicleRepository
                .findByUserIdAndPrimaryVehicleTrueAndArchivedFalse(
                        user.getId()
                )
                .filter(current ->
                        !current.getId()
                                .equals(selectedVehicle.getId())
                )
                .ifPresent(current ->
                        current.setPrimaryVehicle(false)
                );

        selectedVehicle.setPrimaryVehicle(true);

        return VehicleMapper.toResponse(
                vehicleRepository.save(selectedVehicle)
        );
    }

    @Transactional
    public void deleteVehicle(
            Long id,
            String authenticatedEmail
    ) {
        User user =
                userLookup.requireUser(
                        authenticatedEmail
                );

        Vehicle vehicle =
                vehicleAccess.requireActiveVehicle(id, user);

        boolean wasPrimary =
                vehicle.isPrimaryVehicle();

        vehicle.setPrimaryVehicle(false);
        vehicle.setArchived(true);

        vehicleRepository.save(vehicle);

        if (!wasPrimary) {
            return;
        }

        List<Vehicle> remainingVehicles = vehicleRepository.findAllByUserIdAndArchivedFalseOrderByIdDesc(user.getId());

        remainingVehicles.stream()
                .findFirst()
                .ifPresent(nextVehicle -> {
                    nextVehicle.setPrimaryVehicle(true);
                    vehicleRepository.save(nextVehicle);
                });
    }

    private String normalizePlate(String plate) {
        return plate.trim().toUpperCase();
    }
}
