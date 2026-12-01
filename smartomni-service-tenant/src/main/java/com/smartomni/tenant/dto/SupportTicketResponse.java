package com.smartomni.tenant.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * UC-28 / Luồng 13: Thông tin chi tiết yêu cầu hỗ trợ kỹ thuật (Support Ticket).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SupportTicketResponse {

    private Long id;
    private Long tenantId;
    private String tenantName;
    private Long createdBy;
    private Long assignedTo;
    private String subject;
    private String description;
    private String status;
    private String priority;
    private Boolean isSecurityRelated;
    private Long securityAuditLogId;
    private String resolutionNote;
    private Instant slaDueAt;
    private boolean overdue;
    private Instant createdAt;
    private Instant updatedAt;
    private Instant resolvedAt;
}
