package com.smartomni.tenant.service;

import com.smartomni.tenant.dto.ReviewAuditLogRequest;
import com.smartomni.tenant.dto.SecurityAuditLogResponse;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

/**
 * UC-27: Service giám sát bảo mật đa Tenant & xử lý cảnh báo Security Audit Logs.
 */
public interface SecurityAuditLogService {

    Page<SecurityAuditLogResponse> searchLogs(
            Long tenantId,
            String eventType,
            String severity,
            String reviewStatus,
            Pageable pageable);

    SecurityAuditLogResponse reviewLog(Long logId, ReviewAuditLogRequest request);
}
