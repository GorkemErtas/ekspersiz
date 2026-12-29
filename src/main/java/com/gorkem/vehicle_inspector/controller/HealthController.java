package com.gorkem.vehicle_inspector.controller;

import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/health")
public class HealthController {

    private final ApplicationAvailability availability;
    private final JdbcTemplate jdbc;

    public HealthController(ApplicationAvailability availability, JdbcTemplate jdbc) {
        this.availability = availability;
        this.jdbc = jdbc;
    }

    @GetMapping("/ready")
    public ResponseEntity<Map<String, String>> readiness() {
        if (availability.getReadinessState() == ReadinessState.ACCEPTING_TRAFFIC) {
            try {
                if (Integer.valueOf(1).equals(jdbc.queryForObject("SELECT 1", Integer.class))) {
                    return ResponseEntity.ok(Map.of("status", "READY"));
                }
            } catch (DataAccessException ignored) {
                // Avoid disclosing connection details on the public endpoint.
            }
        }
        return ResponseEntity.status(503).body(Map.of("status", "NOT_READY"));
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> checkHealth() {
        Map<String, Object> response = Map.of(
                "status", "UP",
                "application", "Vehicle Inspector API",
                "timestamp", LocalDateTime.now()
        );

        return ResponseEntity.ok(response);
    }
}
