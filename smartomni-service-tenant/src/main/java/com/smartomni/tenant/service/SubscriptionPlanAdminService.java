package com.smartomni.tenant.service;

import com.smartomni.tenant.dto.PlanImpactWarningResponse;
import com.smartomni.tenant.dto.SubscriptionPlanResponse;
import com.smartomni.tenant.dto.UpsertSubscriptionPlanRequest;

import java.util.List;

/**
 * UC-29: Service quản trị gói dịch vụ & Feature Flags cho Super Admin.
 */
public interface SubscriptionPlanAdminService {

    List<SubscriptionPlanResponse> getAllPlans();

    PlanImpactWarningResponse getPlanImpact(Long planId);

    SubscriptionPlanResponse createPlan(UpsertSubscriptionPlanRequest request);

    SubscriptionPlanResponse updatePlan(Long planId, UpsertSubscriptionPlanRequest request);

    PlanImpactWarningResponse deactivatePlan(Long planId);
}
