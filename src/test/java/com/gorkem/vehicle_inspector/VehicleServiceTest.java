package com.gorkem.vehicle_inspector;

import com.gorkem.vehicle_inspector.dto.response.VehicleResponse;
import com.gorkem.vehicle_inspector.entity.User;
import com.gorkem.vehicle_inspector.entity.Vehicle;
import com.gorkem.vehicle_inspector.repository.VehicleRepository;
import com.gorkem.vehicle_inspector.repository.VehicleMileageRecordRepository;
import com.gorkem.vehicle_inspector.service.UserLookup;
import com.gorkem.vehicle_inspector.service.SubscriptionService;
import com.gorkem.vehicle_inspector.service.VehicleService;
import com.gorkem.vehicle_inspector.service.VehicleTrackingInitializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class VehicleServiceTest {

    @Mock
    private VehicleRepository vehicleRepository;

    @Mock
    private SubscriptionService subscriptionService;

    @Mock
    private UserLookup userLookup;
    @Mock private VehicleTrackingInitializer trackingInitializer;
    @Mock private VehicleMileageRecordRepository mileageRecords;

    private VehicleService service;

    @BeforeEach
    void setUp() {
        service = new VehicleService(
                vehicleRepository,
                new com.gorkem.vehicle_inspector.service.VehicleAccessService(vehicleRepository),
                subscriptionService,
                userLookup,
                trackingInitializer,
                mileageRecords,
                java.time.Clock.systemDefaultZone()
        );
    }

    @Test
    void personalUserShouldSeeOwnVehicles() {
        User user = mock(User.class);

        when(user.getId()).thenReturn(1L);

        when(userLookup.requireUser(
                "user@example.com"
        )).thenReturn(user);

        Vehicle vehicle = new Vehicle(
                "35ABC123",
                "BMW",
                "320i",
                2022,
                30000,
                user
        );

        when(vehicleRepository
                .findAllByUserIdAndArchivedFalseOrderByIdDesc(1L))
                .thenReturn(List.of(vehicle));

        List<VehicleResponse> result =
                service.getMyVehicles(
                        "user@example.com"
                );

        assertEquals(1, result.size());

        verify(vehicleRepository)
                .findAllByUserIdAndArchivedFalseOrderByIdDesc(1L);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(longs = {0, 1})
    void onlyTheFirstVehicleIsPrimaryUsingTheCountFromTheSlotCheck(long activeCount) {
        User user = mock(User.class);

        when(userLookup.requireUser(
                "user@example.com"
        )).thenReturn(user);
        when(vehicleRepository.existsByPlate("35ABC123"))
                .thenReturn(false);

        when(subscriptionService.validateVehicleLimit(user)).thenReturn(activeCount);

        when(vehicleRepository.save(any(Vehicle.class)))
                .thenAnswer(invocation ->
                        invocation.getArgument(0)
                );

        var request =
                new com.gorkem.vehicle_inspector.dto.request.CreateVehicleRequest();

        request.setPlate("35ABC123");
        request.setBrand("BMW");
        request.setModel("320i");
        request.setModelYear(2022);
        request.setMileage(30000);

        var response = service.createVehicle(request, "user@example.com");
        assertEquals(activeCount == 0, response.isPrimaryVehicle());
        verify(vehicleRepository, never()).countByUserIdAndArchivedFalse(anyLong());

        verify(subscriptionService)
                .validateVehicleLimit(user);
    }
}
