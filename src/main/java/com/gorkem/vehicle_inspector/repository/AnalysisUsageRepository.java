package com.gorkem.vehicle_inspector.repository;

import com.gorkem.vehicle_inspector.entity.AnalysisUsage;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AnalysisUsageRepository
        extends JpaRepository<AnalysisUsage, Long> {

    void deleteAllByUserId(Long userId);
}