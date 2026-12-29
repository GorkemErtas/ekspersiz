package com.gorkem.vehicle_inspector.controller;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/app")
public class AppVersionController {

    private final int minimumAndroidBuild;

    public AppVersionController(
            @Value("${application.mobile.minimum-android-build:1}") int minimumAndroidBuild
    ) {
        this.minimumAndroidBuild = minimumAndroidBuild;
    }

    @GetMapping("/version")
    public ResponseEntity<AppVersionResponse> getVersion() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new AppVersionResponse(minimumAndroidBuild));
    }

    public record AppVersionResponse(int minimumAndroidBuild) {
    }
}
