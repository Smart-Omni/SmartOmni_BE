package com.smartomni.tenant.controller;

import com.smartomni.common.dto.ApiResponse;
import com.smartomni.tenant.dto.PlanImpactWarningResponse;
import com.smartomni.tenant.dto.SubscriptionPlanResponse;
import com.smartomni.tenant.dto.UpsertSubscriptionPlanRequest;
import com.smartomni.tenant.service.SubscriptionPlanAdminService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * UC-29: Controller quản lý gói dịch vụ & Feature Flags hệ thống.
 */
@RestController
@RequestMapping("/api/v1/subscription-plans")
@RequiredArgsConstructor
public class SubscriptionPlanAdminController {

    private final SubscriptionPlanAdminService subscriptionPlanAdminService;

    @PreAuthorize("isAuthenticated()")
    @GetMapping
    public ApiResponse<List<SubscriptionPlanResponse>> getAllPlans() {
        return ApiResponse.success(subscriptionPlanAdminService.getAllPlans());
    }

    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @GetMapping("/{planId}/impact")
    public ApiResponse<PlanImpactWarningResponse> getPlanImpact(@PathVariable Long planId) {
        return ApiResponse.success(subscriptionPlanAdminService.getPlanImpact(planId));
    }

    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<SubscriptionPlanResponse> createPlan(@Valid @RequestBody UpsertSubscriptionPlanRequest request) {
        return ApiResponse.success("Tạo gói dịch vụ thành công", subscriptionPlanAdminService.createPlan(request));
    }

    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @PutMapping("/{planId}")
    public ApiResponse<SubscriptionPlanResponse> updatePlan(
            @PathVariable Long planId,
            @Valid @RequestBody UpsertSubscriptionPlanRequest request) {
        return ApiResponse.success("Cập nhật gói dịch vụ thành công", subscriptionPlanAdminService.updatePlan(planId, request));
    }

    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @DeleteMapping("/{planId}")
    public ApiResponse<PlanImpactWarningResponse> deactivatePlan(@PathVariable Long planId) {
        return ApiResponse.success("Đã vô hiệu hóa gói dịch vụ", subscriptionPlanAdminService.deactivatePlan(planId));
    }
}
