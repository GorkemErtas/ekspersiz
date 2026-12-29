package com.gorkem.vehicle_inspector;

import com.gorkem.vehicle_inspector.controller.AppVersionController;
import com.gorkem.vehicle_inspector.controller.HealthController;
import org.junit.jupiter.api.Test;
import org.springframework.boot.availability.ApplicationAvailability;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class DeploymentHealthTest {
    @Test
    void readinessRequiresCompletedStartupAndDatabaseAccess() throws Exception {
        var availability = mock(ApplicationAvailability.class);
        var jdbc = mock(JdbcTemplate.class);
        var mvc = MockMvcBuilders.standaloneSetup(new HealthController(availability, jdbc)).build();
        when(availability.getReadinessState()).thenReturn(ReadinessState.REFUSING_TRAFFIC);
        mvc.perform(get("/api/v1/health/ready")).andExpect(status().isServiceUnavailable());
        verifyNoInteractions(jdbc);
        when(availability.getReadinessState()).thenReturn(ReadinessState.ACCEPTING_TRAFFIC);
        when(jdbc.queryForObject("SELECT 1", Integer.class)).thenReturn(1)
                .thenThrow(new DataAccessResourceFailureException("private details"));
        mvc.perform(get("/api/v1/health/ready")).andExpect(status().isOk());
        mvc.perform(get("/api/v1/health/ready")).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value("NOT_READY"));
        mvc.perform(get("/api/v1/health")).andExpect(status().isOk());
    }

    @Test
    void versionPolicyCannotBeCached() throws Exception {
        MockMvcBuilders.standaloneSetup(new AppVersionController(53)).build()
                .perform(get("/api/v1/app/version"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.minimumAndroidBuild").value(53));
    }
}
