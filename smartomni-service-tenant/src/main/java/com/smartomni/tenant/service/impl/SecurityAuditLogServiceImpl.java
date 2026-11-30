package com.smartomni.tenant.service.impl;

import com.smartomni.common.exception.BusinessException;
import com.smartomni.common.exception.ResourceNotFoundException;
import com.smartomni.common.tenant.TenantContext;
import com.smartomni.tenant.dto.ReviewAuditLogRequest;
import com.smartomni.tenant.dto.SecurityAuditLogResponse;
import com.smartomni.tenant.entity.SecurityAuditLog;
import com.smartomni.tenant.entity.Tenant;
import com.smartomni.tenant.repository.SecurityAuditLogRepository;
import com.smartomni.tenant.repository.TenantRepository;
import com.smartomni.tenant.service.SecurityAuditLogService;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Implementation of UC-27 / Luồng 14: Security Audit Logs cho Super Admin.
 */
@Service
@RequiredArgsConstructor
public class SecurityAuditLogServiceImpl implements SecurityAuditLogService {

    private final SecurityAuditLogRepository securityAuditLogRepository;
    private final TenantRepository tenantRepository;

    @Override
    @Transactional(readOnly = true)
    public Page<SecurityAuditLogResponse> searchLogs(
            Long tenantId,
            String eventType,
            String severity,
            String reviewStatus,
            Pageable pageable) {
        SecurityAuditLog.SecurityEventType eventTypeFilter = parseEventType(eventType);
        String severityFilter = normalizeUpper(severity);
        String reviewStatusFilter = normalizeUpper(reviewStatus);

        Specification<SecurityAuditLog> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (tenantId != null) {
                predicates.add(cb.equal(root.get("tenantId"), tenantId));
            }
            if (eventTypeFilter != null) {
                predicates.add(cb.equal(root.get("eventType"), eventTypeFilter));
            }
            if (severityFilter != null) {
                predicates.add(cb.equal(cb.upper(root.get("severity")), severityFilter));
            }
            if (reviewStatusFilter != null) {
                predicates.add(cb.equal(cb.upper(root.get("reviewStatus")), reviewStatusFilter));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };

        Pageable effectivePageable = pageable.getSort().isSorted()
                ? pageable
                : PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by(Sort.Direction.DESC, "detectedAt"));

        Page<SecurityAuditLog> logPage = securityAuditLogRepository.findAll(spec, effectivePageable);
        List<SecurityAuditLog> logs = logPage.getContent();
        if (logs.isEmpty()) {
            return new PageImpl<>(Collections.emptyList(), effectivePageable, logPage.getTotalElements());
        }

        Set<Long> tenantIds = logs.stream()
                .map(SecurityAuditLog::getTenantId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());

        Map<Long, String> tenantNameMap = tenantIds.isEmpty()
                ? Collections.emptyMap()
                : tenantRepository.findAllById(tenantIds).stream()
                .collect(Collectors.toMap(Tenant::getId, Tenant::getName, (a, b) -> a));

        Map<Long, Long> violationCountMap = new HashMap<>();
        if (!tenantIds.isEmpty()) {
            List<Object[]> countRows = securityAuditLogRepository.countByTenantIds(new ArrayList<>(tenantIds));
            if (countRows != null) {
                for (Object[] row : countRows) {
                    if (row != null && row.length >= 2 && row[0] != null && row[1] != null) {
                        violationCountMap.put(((Number) row[0]).longValue(), ((Number) row[1]).longValue());
                    }
                }
            }
        }

        List<SecurityAuditLogResponse> content = logs.stream()
                .map(item -> toResponse(
                        item,
                        item.getTenantId() != null ? tenantNameMap.get(item.getTenantId()) : null,
                        item.getTenantId() != null ? violationCountMap.getOrDefault(item.getTenantId(), 0L) : 0L))
                .toList();

        return new PageImpl<>(content, effectivePageable, logPage.getTotalElements());
    }

    @Override
    @Transactional
    public SecurityAuditLogResponse reviewLog(Long logId, ReviewAuditLogRequest request) {
        SecurityAuditLog auditLog = securityAuditLogRepository.findById(logId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy bản ghi cảnh báo bảo mật với ID: " + logId));

        auditLog.setReviewStatus(request.getReviewStatus().name());
        auditLog.setReviewNote(request.getReviewNote());
        auditLog.setReviewedBy(TenantContext.getCurrentUserId());
        auditLog.setReviewedAt(Instant.now());

        SecurityAuditLog saved = securityAuditLogRepository.save(auditLog);

        String tenantName = saved.getTenantId() != null
                ? tenantRepository.findById(saved.getTenantId()).map(Tenant::getName).orElse(null)
                : null;
        long violationCount = saved.getTenantId() != null
                ? securityAuditLogRepository.countByTenantId(saved.getTenantId())
                : 0L;

        return toResponse(saved, tenantName, violationCount);
    }

    private SecurityAuditLog.SecurityEventType parseEventType(String rawEventType) {
        if (rawEventType == null || rawEventType.isBlank()) {
            return null;
        }
        try {
            return SecurityAuditLog.SecurityEventType.valueOf(rawEventType.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(
                    "Loại sự kiện bảo mật không hợp lệ (chỉ chấp nhận RLS_VIOLATION, CROSS_TENANT_TEST, LOGIN_FAILURE, BRUTE_FORCE_LOCK)",
                    HttpStatus.BAD_REQUEST,
                    "INVALID_SECURITY_EVENT_TYPE");
        }
    }

    private String normalizeUpper(String value) {
        return (value == null || value.isBlank()) ? null : value.trim().toUpperCase(Locale.ROOT);
    }

    private SecurityAuditLogResponse toResponse(SecurityAuditLog logItem, String tenantName, long tenantViolationCount) {
        return SecurityAuditLogResponse.builder()
                .id(logItem.getId())
                .tenantId(logItem.getTenantId())
                .tenantName(tenantName)
                .eventType(logItem.getEventType() != null ? logItem.getEventType().name() : null)
                .severity(logItem.getSeverity())
                .details(logItem.getDetails())
                .sessionTenantId(logItem.getSessionTenantId())
                .reviewStatus(logItem.getReviewStatus())
                .reviewedBy(logItem.getReviewedBy())
                .reviewedAt(logItem.getReviewedAt())
                .reviewNote(logItem.getReviewNote())
                .detectedAt(logItem.getDetectedAt())
                .tenantViolationCount(tenantViolationCount)
                .build();
    }
}
