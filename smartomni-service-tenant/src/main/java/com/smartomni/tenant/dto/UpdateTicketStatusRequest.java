package com.smartomni.tenant.dto;

import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * UC-28 / Luồng 13: Request cập nhật trạng thái xử lý & đóng Support Ticket (Super Admin).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UpdateTicketStatusRequest {

    @NotNull(message = "Trạng thái ticket không được để trống")
    private TargetTicketStatus status;

    private String resolutionNote;

    private Boolean isSecurityRelated;

    private Long securityAuditLogId;

    public enum TargetTicketStatus {
        IN_PROGRESS,
        RESOLVED
    }
}
