package com.smartomni.ai.controller;

import com.smartomni.ai.dto.insights.OrderOutcomesResponse;
import com.smartomni.ai.dto.insights.ShopHealthInsightsResponse;
import com.smartomni.ai.service.ShopHealthInsightsService;
import com.smartomni.common.dto.ApiResponse;
import com.smartomni.common.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Deterministic Shop Health & Order Outcomes endpoints for "Sức khỏe Shop".
 */
@RestController
@RequestMapping("/api/v1/ai/insights")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('TENANT_ADMIN', 'MANAGER')")
public class HealthInsightsController {

    private final ShopHealthInsightsService shopHealthInsightsService;

    @GetMapping("/health")
    public ApiResponse<ShopHealthInsightsResponse> getShopHealth() {
        return ApiResponse.success(shopHealthInsightsService.getShopHealth(TenantContext.getTenantId()));
    }

    @GetMapping("/outcomes")
    public ApiResponse<OrderOutcomesResponse> getOrderOutcomes(
            @RequestParam(defaultValue = "7") int periodDays) {
        return ApiResponse.success(shopHealthInsightsService.getOrderOutcomes(TenantContext.getTenantId(), periodDays));
    }
}
