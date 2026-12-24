package com.gorkem.vehicle_inspector.service;

import com.gorkem.vehicle_inspector.dto.response.*;
import com.gorkem.vehicle_inspector.entity.*;
import com.gorkem.vehicle_inspector.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;

@Service
public class AiAssistantToolService {
    private final UserLookup userLookup;
    private final VehicleRepository vehicles;
    private final VehicleAccessService vehicleAccess;
    private final VehicleReminderRepository reminders;
    private final DamageInspectionRepository inspections;

    public AiAssistantToolService(UserLookup userLookup, VehicleRepository vehicles,
            VehicleAccessService vehicleAccess, VehicleReminderRepository reminders, DamageInspectionRepository inspections) {
        this.userLookup=userLookup; this.vehicles=vehicles; this.vehicleAccess=vehicleAccess; this.reminders=reminders; this.inspections=inspections;
    }

    @Transactional(readOnly = true)
    public List<AiAssistantVehicleToolResponse> getMyVehicles(String email) {
        User user=userLookup.requireUser(email);
        var result=vehicles.findAllByUserIdAndArchivedFalseOrderByIdDesc(user.getId());
        return result.stream().map(this::vehicleDto).toList();
    }

    @Transactional(readOnly = true)
    public AiAssistantVehicleToolResponse getVehicle(Long vehicleId, String email) {
        User user=userLookup.requireUser(email);
        return vehicleDto(vehicleAccess.requireActiveVehicle(vehicleId, user));
    }

    @Transactional(readOnly = true)
    public List<AiAssistantReminderToolResponse> getUpcomingReminders(Long vehicleId, String email) {
        User user=userLookup.requireUser(email); vehicleAccess.requireActiveVehicle(vehicleId, user);
        return reminders.findAllByVehicleIdAndCompletedAtIsNullOrderByDueDateAscIdAsc(vehicleId).stream().limit(10)
                .map(r -> new AiAssistantReminderToolResponse(r.getId(), r.getReminderType().name(), r.getTitle(), r.getDueDate(), r.getDueMileage())).toList();
    }

    @Transactional(readOnly = true)
    public List<AiAssistantDamageToolResponse> getDamageHistory(Long vehicleId, String email) {
        User user=userLookup.requireUser(email); vehicleAccess.requireActiveVehicle(vehicleId, user);
        return inspections.findAllByVehicleIdOrderByCreatedAtDesc(vehicleId).stream()
                .filter(i -> i.getStatus() == InspectionStatus.COMPLETED).limit(10)
                .map(i -> new AiAssistantDamageToolResponse(i.getId(), i.getDamageSeverity()==null?null:i.getDamageSeverity().name(),
                        i.getConfidenceScore(), i.getAnalysisMessage(), i.getCompletedAt(),
                        i.getAnalysisSchemaVersion(), i.getAnalysisModelVersion(),
                        i.getRepairRecommendations().stream().map(r -> r.getDamageType().name()).distinct().toList(),
                        i.getRepairRecommendations().stream().flatMap(r -> r.getAffectedParts().stream())
                                .map(Enum::name).distinct().toList())).toList();
    }

    private AiAssistantVehicleToolResponse vehicleDto(Vehicle v) {
        return new AiAssistantVehicleToolResponse(v.getId(), v.getPlate(), v.getBrand(), v.getModel(), v.getModelYear(), v.getMileage(), v.isPrimaryVehicle());
    }
}
