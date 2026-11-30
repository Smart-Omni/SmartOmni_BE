package com.smartomni.tenant.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * UC-28 / Luồng 13: Request tạo Support Ticket từ phía Tenant Admin / Manager.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateSupportTicketRequest {

    @NotBlank(message = "Tiêu đề yêu cầu hỗ trợ không được để trống")
    private String subject;

    @NotBlank(message = "Mô tả sự cố không được để trống")
    private String description;

    @Builder.Default
    private String priority = "MEDIUM";

    @Builder.Default
    private Boolean isSecurityRelated = false;

    private Long securityAuditLogId;
}
