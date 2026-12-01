package com.smartomni.tenant.controller;

import com.smartomni.common.dto.ApiResponse;
import com.smartomni.tenant.dto.ReviewAuditLogRequest;
import com.smartomni.tenant.dto.SecurityAuditLogResponse;
import com.smartomni.tenant.service.SecurityAuditLogService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * UC-27 / Luồng 14: Controller giám sát bảo mật đa Tenant & xử lý cảnh báo RLS.
 */
@RestController
@RequestMapping("/api/v1/security-audit-logs")
@PreAuthorize("hasRole('SUPER_ADMIN')")
@RequiredArgsConstructor
public class SecurityAuditLogController {

    private final SecurityAuditLogService securityAuditLogService;

    @GetMapping
    public ApiResponse<Page<SecurityAuditLogResponse>> listSecurityAuditLogs(
            @RequestParam(required = false) Long tenantId,
            @RequestParam(required = false) String eventType,
            @RequestParam(required = false) String severity,
            @RequestParam(required = false) String reviewStatus,
            Pageable pageable) {
        return ApiResponse.success(
                securityAuditLogService.searchLogs(tenantId, eventType, severity, reviewStatus, pageable));
    }

    @PatchMapping("/{id}/review")
    public ApiResponse<SecurityAuditLogResponse> reviewSecurityAuditLog(
            @PathVariable Long id,
            @Valid @RequestBody ReviewAuditLogRequest request) {
        return ApiResponse.success(
                "Đã cập nhật trạng thái xử lý cảnh báo bảo mật",
                securityAuditLogService.reviewLog(id, request));
    }
}
