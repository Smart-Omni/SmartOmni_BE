package com.smartomni.ai.controller;

import com.smartomni.ai.dto.advisor.AdvisorSnapshotResponse;
import com.smartomni.ai.dto.advisor.GenerateSnapshotRequest;
import com.smartomni.ai.dto.advisor.MarginGuardrailResponse;
import com.smartomni.ai.dto.advisor.MarginGuardrailResponse.MarginCheckRequest;
import com.smartomni.ai.dto.advisor.PlanningConfigDto;
import com.smartomni.ai.dto.advisor.PlanningConfigsResponse;
import com.smartomni.ai.dto.advisor.UpsertPlanningConfigRequest;
import com.smartomni.ai.dto.advisor.WhatIfSimulationResponse;
import com.smartomni.ai.dto.advisor.WhatIfSimulationResponse.WhatIfSimulationRequest;
import com.smartomni.ai.service.InventoryAdvisorService;
import com.smartomni.common.dto.ApiResponse;
import com.smartomni.common.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/**
 * PRO-plan AI Inventory Advisor endpoints: persisted inventory snapshots and SKU/tenant planning parameters.
 */
@RestController
@RequestMapping("/api/v1/ai/advisor")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('TENANT_ADMIN', 'MANAGER')")
public class InventoryAdvisorController {

    private final InventoryAdvisorService inventoryAdvisorService;

    @GetMapping("/snapshots/latest")
    public ApiResponse<AdvisorSnapshotResponse> getLatestSnapshot() {
        return ApiResponse.success(inventoryAdvisorService.getLatestSnapshot(TenantContext.getTenantId()));
    }

    @PostMapping("/snapshots")
    public ApiResponse<AdvisorSnapshotResponse> generateSnapshot(@RequestBody(required = false) GenerateSnapshotRequest request) {
        return ApiResponse.success("Đã tạo bản phân tích tồn kho",
                inventoryAdvisorService.generateSnapshot(TenantContext.getTenantId(), TenantContext.getCurrentUserId(), request));
    }

    @GetMapping("/planning-configs")
    public ApiResponse<PlanningConfigsResponse> getPlanningConfigs() {
        return ApiResponse.success(inventoryAdvisorService.getPlanningConfigs(TenantContext.getTenantId()));
    }

    @PutMapping("/planning-configs/default")
    public ApiResponse<PlanningConfigDto> upsertDefaultPlanningConfig(@RequestBody UpsertPlanningConfigRequest request) {
        return ApiResponse.success("Đã lưu tham số nhập hàng mặc định",
                inventoryAdvisorService.upsertDefaultPlanningConfig(
                        TenantContext.getTenantId(), TenantContext.getCurrentUserId(), request));
    }

    @PutMapping("/planning-configs/skus/{skuId}")
    public ApiResponse<PlanningConfigDto> upsertSkuPlanningConfig(
            @PathVariable Long skuId,
            @RequestBody UpsertPlanningConfigRequest request) {
        return ApiResponse.success("Đã lưu tham số nhập hàng cho SKU",
                inventoryAdvisorService.upsertSkuPlanningConfig(
                        TenantContext.getTenantId(), TenantContext.getCurrentUserId(), skuId, request));
    }

    @PostMapping("/margin-check")
    public ApiResponse<MarginGuardrailResponse> checkPreSaleMargin(@RequestBody MarginCheckRequest request) {
        return ApiResponse.success(inventoryAdvisorService.checkPreSaleMargin(TenantContext.getTenantId(), request));
    }

    @PostMapping("/what-if")
    public ApiResponse<WhatIfSimulationResponse> simulateWhatIf(@RequestBody WhatIfSimulationRequest request) {
        return ApiResponse.success(inventoryAdvisorService.simulateWhatIf(TenantContext.getTenantId(), request));
    }
}
