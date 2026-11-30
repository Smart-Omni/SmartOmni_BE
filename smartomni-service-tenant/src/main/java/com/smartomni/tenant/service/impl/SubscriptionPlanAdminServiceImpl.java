package com.smartomni.tenant.service.impl;

import com.smartomni.common.constant.AppConstants;
import com.smartomni.common.exception.BusinessException;
import com.smartomni.common.exception.ResourceNotFoundException;
import com.smartomni.common.tenant.TenantContext;
import com.smartomni.tenant.dto.PlanImpactWarningResponse;
import com.smartomni.tenant.dto.SubscriptionPlanResponse;
import com.smartomni.tenant.dto.UpsertSubscriptionPlanRequest;
import com.smartomni.tenant.entity.PlanFeatureFlag;
import com.smartomni.tenant.entity.SubscriptionPlan;
import com.smartomni.tenant.repository.PlanFeatureFlagRepository;
import com.smartomni.tenant.repository.SubscriptionPlanRepository;
import com.smartomni.tenant.repository.TenantRepository;
import com.smartomni.tenant.service.FeatureFlagService;
import com.smartomni.tenant.service.SubscriptionPlanAdminService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Implementation of UC-29: Quản lý gói dịch vụ & Feature Flags (Super Admin).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SubscriptionPlanAdminServiceImpl implements SubscriptionPlanAdminService {

    private final SubscriptionPlanRepository subscriptionPlanRepository;
    private final PlanFeatureFlagRepository planFeatureFlagRepository;
    private final TenantRepository tenantRepository;
    private final FeatureFlagService featureFlagService;

    @PersistenceContext
    private EntityManager entityManager;

    @Override
    @Transactional(readOnly = true)
    public List<SubscriptionPlanResponse> getAllPlans() {
        List<SubscriptionPlan> plans = subscriptionPlanRepository.findAllByOrderByIdAsc();
        if (plans.isEmpty()) {
            return Collections.emptyList();
        }

        List<Long> planIds = plans.stream().map(SubscriptionPlan::getId).filter(Objects::nonNull).toList();
        Map<Long, List<PlanFeatureFlag>> flagsByPlan = planIds.isEmpty()
                ? Collections.emptyMap()
                : planFeatureFlagRepository.findByPlanIdIn(planIds).stream()
                .collect(Collectors.groupingBy(PlanFeatureFlag::getPlanId));

        Map<Long, Long> tenantCountMap = new HashMap<>();
        List<Object[]> countRows = tenantRepository.countTenantsGroupedByPlanId();
        if (countRows != null) {
            for (Object[] row : countRows) {
                if (row != null && row.length >= 2 && row[0] != null && row[1] != null) {
                    tenantCountMap.put(((Number) row[0]).longValue(), ((Number) row[1]).longValue());
                }
            }
        }

        return plans.stream()
                .map(plan -> toResponse(
                        plan,
                        flagsByPlan.getOrDefault(plan.getId(), Collections.emptyList()),
                        tenantCountMap.getOrDefault(plan.getId(), 0L)))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public PlanImpactWarningResponse getPlanImpact(Long planId) {
        SubscriptionPlan plan = getPlanOrThrow(planId);
        long affectedTenants = tenantRepository.countByPlanId(planId);
        long activeAiTrainingJobs = countActiveAiTrainingJobs(planId, null);

        String warningMessage = buildImpactWarningMessage(plan.getName(), affectedTenants, activeAiTrainingJobs);

        return PlanImpactWarningResponse.builder()
                .planId(plan.getId())
                .planName(plan.getName())
                .affectedTenantsCount(affectedTenants)
                .activeAiTrainingJobsCount(activeAiTrainingJobs)
                .warningMessage(warningMessage)
                .build();
    }

    @Override
    @Transactional
    public SubscriptionPlanResponse createPlan(UpsertSubscriptionPlanRequest request) {
        String cleanName = request.getName().trim();
        if (subscriptionPlanRepository.existsByNameIgnoreCase(cleanName)) {
            throw new BusinessException("Tên gói dịch vụ đã tồn tại: " + cleanName,
                    HttpStatus.CONFLICT, "SUBSCRIPTION_PLAN_ALREADY_EXISTS");
        }

        SubscriptionPlan plan = new SubscriptionPlan();
        plan.setName(cleanName);
        plan.setDescription(request.getDescription());
        plan.setPrice(request.getPrice());
        plan.setBillingInterval(parseBillingInterval(request.getBillingInterval()));
        plan.setMaxSkus(request.getMaxSkus());
        plan.setMaxMarketplaceConnections(request.getMaxMarketplaceConnections());
        plan.setStorageLimitMb(request.getStorageLimitMb());
        plan.setIsActive(request.getIsActive() != null ? request.getIsActive() : Boolean.TRUE);
        plan.setUpdatedBy(TenantContext.getCurrentUserId());

        SubscriptionPlan savedPlan = subscriptionPlanRepository.save(plan);
        List<PlanFeatureFlag> savedFlags = upsertFeatureFlags(savedPlan.getId(), request.getFeatureFlags());
        featureFlagService.evictFeatureFlagCacheByPlan(savedPlan.getId());

        return toResponse(savedPlan, savedFlags, 0L);
    }

    @Override
    @Transactional
    public SubscriptionPlanResponse updatePlan(Long planId, UpsertSubscriptionPlanRequest request) {
        SubscriptionPlan plan = getPlanOrThrow(planId);

        String cleanName = request.getName().trim();
        if (subscriptionPlanRepository.existsByNameIgnoreCaseAndIdNot(cleanName, planId)) {
            throw new BusinessException("Tên gói dịch vụ đã tồn tại: " + cleanName,
                    HttpStatus.CONFLICT, "SUBSCRIPTION_PLAN_ALREADY_EXISTS");
        }

        Map<String, Boolean> existingFlags = planFeatureFlagRepository.findByPlanId(planId).stream()
                .collect(Collectors.toMap(
                        f -> normalizeFeatureKey(f.getFeatureKey()),
                        PlanFeatureFlag::isEnabled,
                        (a, b) -> b));

        Map<String, Boolean> requestedFlags = normalizeRequestedFlags(request.getFeatureFlags());

        boolean forecastDisabled = isDisabledTransition(existingFlags, requestedFlags, AppConstants.FEATURE_DEMAND_FORECASTING);
        boolean recommendationDisabled = isDisabledTransition(existingFlags, requestedFlags, AppConstants.FEATURE_RECOMMENDATION_ENGINE);
        boolean aiFeaturesDisabled = isDisabledTransition(existingFlags, requestedFlags, "ai_features");
        boolean limitsReduced = isLimitReduced(plan, request);

        // Luồng 7 bước 7.3b-1 & 7.3b-2: Graceful handling nếu có AI model training job đang chạy trước khi tắt feature / giảm hạn mức
        if (forecastDisabled || recommendationDisabled || aiFeaturesDisabled || limitsReduced) {
            if (aiFeaturesDisabled || limitsReduced || (forecastDisabled && recommendationDisabled)) {
                gracefullyStopActiveAiTrainingJobs(planId, null);
            } else {
                if (forecastDisabled) {
                    gracefullyStopActiveAiTrainingJobs(planId, "demand_forecasting");
                }
                if (recommendationDisabled) {
                    gracefullyStopActiveAiTrainingJobs(planId, "recommendation");
                }
            }
        }

        plan.setName(cleanName);
        plan.setDescription(request.getDescription());
        plan.setPrice(request.getPrice());
        if (request.getBillingInterval() != null && !request.getBillingInterval().isBlank()) {
            plan.setBillingInterval(parseBillingInterval(request.getBillingInterval()));
        }
        plan.setMaxSkus(request.getMaxSkus());
        plan.setMaxMarketplaceConnections(request.getMaxMarketplaceConnections());
        plan.setStorageLimitMb(request.getStorageLimitMb());
        if (request.getIsActive() != null) {
            plan.setIsActive(request.getIsActive());
        }
        plan.setUpdatedBy(TenantContext.getCurrentUserId());

        SubscriptionPlan savedPlan = subscriptionPlanRepository.save(plan);
        List<PlanFeatureFlag> updatedFlags = upsertFeatureFlags(planId, requestedFlags);

        // Luồng 7 bước 7.3b-3: Invalidate ngay Redis Cache feature flags cho gói dịch vụ
        featureFlagService.evictFeatureFlagCacheByPlan(planId);

        long affectedTenants = tenantRepository.countByPlanId(planId);
        return toResponse(savedPlan, updatedFlags, affectedTenants);
    }

    @Override
    @Transactional
    public PlanImpactWarningResponse deactivatePlan(Long planId) {
        SubscriptionPlan plan = getPlanOrThrow(planId);
        long affectedTenants = tenantRepository.countByPlanId(planId);
        long activeAiTrainingJobs = countActiveAiTrainingJobs(planId, null);

        plan.setIsActive(Boolean.FALSE);
        plan.setUpdatedBy(TenantContext.getCurrentUserId());
        subscriptionPlanRepository.save(plan);

        featureFlagService.evictFeatureFlagCacheByPlan(planId);

        String message = affectedTenants > 0
                ? String.format("Đã vô hiệu hóa gói '%s' cho đăng ký mới. Hiện vẫn còn %d Tenant đang sử dụng gói này.",
                plan.getName(), affectedTenants)
                : String.format("Đã vô hiệu hóa gói '%s'. Không có Tenant nào bị ảnh hưởng.", plan.getName());

        return PlanImpactWarningResponse.builder()
                .planId(plan.getId())
                .planName(plan.getName())
                .affectedTenantsCount(affectedTenants)
                .activeAiTrainingJobsCount(activeAiTrainingJobs)
                .warningMessage(message)
                .build();
    }

    private SubscriptionPlan getPlanOrThrow(Long planId) {
        return subscriptionPlanRepository.findById(planId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy gói dịch vụ với ID: " + planId));
    }

    private SubscriptionPlan.BillingInterval parseBillingInterval(String rawInterval) {
        if (rawInterval == null || rawInterval.isBlank()) {
            return SubscriptionPlan.BillingInterval.MONTHLY;
        }
        try {
            return SubscriptionPlan.BillingInterval.valueOf(rawInterval.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BusinessException("Chu kỳ thanh toán không hợp lệ (chỉ chấp nhận MONTHLY hoặc YEARLY)",
                    HttpStatus.BAD_REQUEST, "INVALID_BILLING_INTERVAL");
        }
    }

    private Map<String, Boolean> normalizeRequestedFlags(Map<String, Boolean> rawFlags) {
        if (rawFlags == null || rawFlags.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<String, Boolean> normalized = new LinkedHashMap<>();
        for (Map.Entry<String, Boolean> entry : rawFlags.entrySet()) {
            if (entry.getKey() != null && !entry.getKey().isBlank()) {
                normalized.put(normalizeFeatureKey(entry.getKey()), Boolean.TRUE.equals(entry.getValue()));
            }
        }
        return normalized;
    }

    private String normalizeFeatureKey(String key) {
        return key == null ? "" : key.trim().toLowerCase(Locale.ROOT);
    }

    private boolean isDisabledTransition(Map<String, Boolean> existing, Map<String, Boolean> requested, String key) {
        return Boolean.TRUE.equals(existing.get(key))
                && requested.containsKey(key)
                && Boolean.FALSE.equals(requested.get(key));
    }

    private boolean isLimitReduced(SubscriptionPlan current, UpsertSubscriptionPlanRequest request) {
        boolean skusReduced = current.getMaxSkus() != null && request.getMaxSkus() != null
                && request.getMaxSkus() < current.getMaxSkus();
        boolean shopsReduced = current.getMaxMarketplaceConnections() != null
                && request.getMaxMarketplaceConnections() != null
                && request.getMaxMarketplaceConnections() < current.getMaxMarketplaceConnections();
        boolean storageReduced = current.getStorageLimitMb() != null && request.getStorageLimitMb() != null
                && request.getStorageLimitMb() < current.getStorageLimitMb();
        return skusReduced || shopsReduced || storageReduced;
    }

    private List<PlanFeatureFlag> upsertFeatureFlags(Long planId, Map<String, Boolean> flags) {
        Map<String, Boolean> normalized = normalizeRequestedFlags(flags);
        if (!normalized.isEmpty()) {
            for (Map.Entry<String, Boolean> entry : normalized.entrySet()) {
                PlanFeatureFlag flag = planFeatureFlagRepository
                        .findByPlanIdAndFeatureKey(planId, entry.getKey())
                        .orElseGet(() -> {
                            PlanFeatureFlag created = new PlanFeatureFlag();
                            created.setPlanId(planId);
                            created.setFeatureKey(entry.getKey());
                            return created;
                        });
                flag.setEnabled(Boolean.TRUE.equals(entry.getValue()));
                planFeatureFlagRepository.save(flag);
            }
        }
        return planFeatureFlagRepository.findByPlanId(planId);
    }

    private long countActiveAiTrainingJobs(Long planId, String modelType) {
        if (entityManager == null) {
            return 0L;
        }
        String sql = modelType == null
                ? "SELECT COUNT(*) FROM ai_model_versions amv JOIN tenants t ON t.id = amv.tenant_id " +
                  "WHERE t.plan_id = :planId AND amv.status = 'training'"
                : "SELECT COUNT(*) FROM ai_model_versions amv JOIN tenants t ON t.id = amv.tenant_id " +
                  "WHERE t.plan_id = :planId AND amv.status = 'training' AND amv.model_type = CAST(:modelType AS model_type)";
        var query = entityManager.createNativeQuery(sql).setParameter("planId", planId);
        if (modelType != null) {
            query.setParameter("modelType", modelType);
        }
        Object result = query.getSingleResult();
        return result instanceof Number n ? n.longValue() : 0L;
    }

    private void gracefullyStopActiveAiTrainingJobs(Long planId, String modelType) {
        if (entityManager == null) {
            return;
        }
        long activeJobs = countActiveAiTrainingJobs(planId, modelType);
        if (activeJobs <= 0) {
            return;
        }
        String sql = modelType == null
                ? "UPDATE ai_model_versions SET status = 'rolled_back', updated_at = now() " +
                  "WHERE status = 'training' AND tenant_id IN (SELECT id FROM tenants WHERE plan_id = :planId)"
                : "UPDATE ai_model_versions SET status = 'rolled_back', updated_at = now() " +
                  "WHERE status = 'training' AND model_type = CAST(:modelType AS model_type) " +
                  "AND tenant_id IN (SELECT id FROM tenants WHERE plan_id = :planId)";
        var query = entityManager.createNativeQuery(sql).setParameter("planId", planId);
        if (modelType != null) {
            query.setParameter("modelType", modelType);
        }
        int updated = query.executeUpdate();
        log.warn("Gracefully stopped {} in-flight AI training job(s) (modelType={}) for planId={} before applying plan update",
                updated, modelType == null ? "ALL" : modelType, planId);
    }

    private String buildImpactWarningMessage(String planName, long affectedTenants, long activeAiTrainingJobs) {
        if (affectedTenants == 0 && activeAiTrainingJobs == 0) {
            return String.format("Gói '%s' hiện chưa có Tenant nào sử dụng. Có thể chỉnh sửa hoặc vô hiệu hóa an toàn.", planName);
        }
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("Cảnh báo: Gói '%s' hiện đang có %d Tenant sử dụng.", planName, affectedTenants));
        if (activeAiTrainingJobs > 0) {
            sb.append(String.format(" Có %d tiến trình huấn luyện mô hình AI đang chạy sẽ được dừng an toàn (graceful rollback) nếu tắt tính năng AI hoặc giảm hạn mức.", activeAiTrainingJobs));
        }
        return sb.toString();
    }

    private SubscriptionPlanResponse toResponse(SubscriptionPlan plan, List<PlanFeatureFlag> flags, long affectedTenants) {
        Map<String, Boolean> flagMap = new LinkedHashMap<>();
        if (flags != null) {
            flags.stream()
                    .sorted((a, b) -> String.valueOf(a.getFeatureKey()).compareTo(String.valueOf(b.getFeatureKey())))
                    .forEach(f -> flagMap.put(f.getFeatureKey(), f.isEnabled()));
        }

        return SubscriptionPlanResponse.builder()
                .id(plan.getId())
                .name(plan.getName())
                .description(plan.getDescription())
                .price(plan.getPrice())
                .billingInterval(plan.getBillingInterval() != null ? plan.getBillingInterval().name() : SubscriptionPlan.BillingInterval.MONTHLY.name())
                .maxSkus(plan.getMaxSkus())
                .maxMarketplaceConnections(plan.getMaxMarketplaceConnections())
                .storageLimitMb(plan.getStorageLimitMb())
                .isActive(plan.getIsActive() != null ? plan.getIsActive() : Boolean.TRUE)
                .affectedTenantsCount(affectedTenants)
                .featureFlags(flagMap)
                .updatedAt(plan.getUpdatedAt())
                .build();
    }
}
