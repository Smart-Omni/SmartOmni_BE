package com.smartomni.ai.service.impl;

import com.smartomni.ai.dto.AiModelVersionResponse;
import com.smartomni.ai.entity.AiModelVersion;
import com.smartomni.ai.repository.AiModelVersionRepository;
import com.smartomni.ai.service.AiModelVersionService;
import com.smartomni.common.exception.BusinessException;
import com.smartomni.common.tenant.TenantContext;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Implementation of UC-31: Tra cứu lịch sử phiên bản mô hình AI theo Tenant.
 */
@Service
@RequiredArgsConstructor
public class AiModelVersionServiceImpl implements AiModelVersionService {

    private final AiModelVersionRepository aiModelVersionRepository;

    @Override
    @Transactional(readOnly = true)
    public Page<AiModelVersionResponse> getModelHistory(
            Long tenantId,
            String modelType,
            String status,
            Pageable pageable) {
        Long effectiveTenantId = TenantContext.isSuperAdmin() ? tenantId : TenantContext.getTenantId();
        if (!TenantContext.isSuperAdmin() && effectiveTenantId == null) {
            throw new BusinessException("Không tìm thấy thông tin tenant trong context",
                    HttpStatus.BAD_REQUEST, "TENANT_REQUIRED");
        }

        AiModelVersion.ModelType modelTypeFilter = parseModelType(modelType);
        AiModelVersion.ModelStatus statusFilter = parseModelStatus(status);

        Specification<AiModelVersion> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (effectiveTenantId != null) {
                predicates.add(cb.equal(root.get("tenantId"), effectiveTenantId));
            }
            if (modelTypeFilter != null) {
                predicates.add(cb.equal(root.get("modelType"), modelTypeFilter));
            }
            if (statusFilter != null) {
                predicates.add(cb.equal(root.get("status"), statusFilter));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };

        Pageable effectivePageable = pageable.getSort().isSorted()
                ? pageable
                : PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by(Sort.Direction.DESC, "trainedAt"));

        return aiModelVersionRepository.findAll(spec, effectivePageable)
                .map(this::toResponse);
    }

    private AiModelVersion.ModelType parseModelType(String rawModelType) {
        if (rawModelType == null || rawModelType.isBlank()) {
            return null;
        }
        try {
            return AiModelVersion.ModelType.valueOf(rawModelType.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(
                    "Loại mô hình AI không hợp lệ (chỉ chấp nhận DEMAND_FORECASTING hoặc RECOMMENDATION)",
                    HttpStatus.BAD_REQUEST,
                    "INVALID_MODEL_TYPE");
        }
    }

    private AiModelVersion.ModelStatus parseModelStatus(String rawStatus) {
        if (rawStatus == null || rawStatus.isBlank()) {
            return null;
        }
        try {
            return AiModelVersion.ModelStatus.valueOf(rawStatus.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(
                    "Trạng thái mô hình AI không hợp lệ (chỉ chấp nhận TRAINING, ACTIVE hoặc ROLLED_BACK)",
                    HttpStatus.BAD_REQUEST,
                    "INVALID_MODEL_STATUS");
        }
    }

    private AiModelVersionResponse toResponse(AiModelVersion version) {
        return AiModelVersionResponse.builder()
                .id(version.getId())
                .tenantId(version.getTenantId())
                .modelType(version.getModelType() != null ? version.getModelType().name() : null)
                .versionNumber(version.getVersionNumber())
                .algorithm(version.getAlgorithm())
                .rmse(version.getRmse())
                .mae(version.getMae())
                .wape(version.getWape())
                .baselineRmse(version.getBaselineRmse())
                .baselineMae(version.getBaselineMae())
                .baselineWape(version.getBaselineWape())
                .trainingRows(version.getTrainingRows())
                .skuCount(version.getSkuCount())
                .historyDays(version.getHistoryDays())
                .rollbackReason(version.getRollbackReason())
                .status(version.getStatus() != null ? version.getStatus().name() : null)
                .trainedAt(version.getTrainedAt())
                .createdAt(version.getCreatedAt())
                .build();
    }
}
