package com.smartomni.ai.controller;

import com.smartomni.ai.service.DemandForecastService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * Internal job endpoint invoked only by {@code smartomni-jobs} (Quartz) with
 * {@code X-Internal-Job-Token}. Blocked publicly by Nginx ({@code /internal/}).
 */
@RestController
@RequiredArgsConstructor
@RequestMapping("/internal/jobs")
public class InternalAiJobController {

    private final DemandForecastService demandForecastService;

    @PostMapping("/retrain-forecasts")
    public ResponseEntity<Map<String, Object>> retrainForecasts() {
        int retrainedTenants = demandForecastService.retrainAllActiveTenants();
        return ResponseEntity.ok(Map.of("retrainedTenants", retrainedTenants));
    }
}
