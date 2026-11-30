package com.smartomni.tenant.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * UC-27: Response log cảnh báo bảo mật & vi phạm RLS kèm tổng số lần vi phạm của Tenant.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SecurityAuditLogResponse {

    private Long id;
    private Long tenantId;
    private String tenantName;
    private String eventType;
    private String severity;
    private String details;
    private Long sessionTenantId;
    private String reviewStatus;
    private Long reviewedBy;
    private Instant reviewedAt;
    private String reviewNote;
    private Instant detectedAt;
    private Long tenantViolationCount;
}
