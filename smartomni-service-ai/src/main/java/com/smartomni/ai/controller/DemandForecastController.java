package com.smartomni.ai.controller;

import com.smartomni.ai.dto.forecast.ForecastRunResponse;
import com.smartomni.ai.dto.forecast.ForecastSummaryResponse;
import com.smartomni.ai.entity.DemandForecast;
import com.smartomni.ai.service.DemandForecastService;
import com.smartomni.common.dto.ApiResponse;
import com.smartomni.common.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

/** UC-14/UC-35/UC-37: Demand forecasting training, quality summary, and SKU forecast queries. */
@RestController
@RequestMapping("/api/v1/ai/forecast")
@RequiredArgsConstructor
public class DemandForecastController {

    private final DemandForecastService demandForecastService;

    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'TENANT_ADMIN', 'MANAGER')")
    @PostMapping("/run")
    public ApiResponse<ForecastRunResponse> runForecast() {
        ForecastRunResponse result = demandForecastService.runForecastForTenant(TenantContext.getTenantId());
        String message = (result == null || result.activated())
                ? "Da huan luyen va kich hoat mo hinh du bao nhu cau."
                : "Mo hinh moi da bi rollback de giu nguyen mo hinh tot hon.";
        return ApiResponse.success(message, result);
    }

    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'TENANT_ADMIN', 'MANAGER')")
    @GetMapping("/summary")
    public ApiResponse<ForecastSummaryResponse> getSummary() {
        return ApiResponse.success(demandForecastService.getSummary(TenantContext.getTenantId()));
    }

    @GetMapping("/{skuId}")
    public ApiResponse<List<DemandForecast>> getForecasts(
            @PathVariable Long skuId,
            @RequestParam(value = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(value = "days", required = false) Integer days) {
        return ApiResponse.success(demandForecastService.getForecastsForSku(TenantContext.getTenantId(), skuId, from, days));
    }
}
