package com.smartomni.tenant.dto;

import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * UC-27 / Luồng 14: Đánh dấu cảnh báo bảo mật là REVIEWED hoặc DISMISSED.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class ReviewAuditLogRequest {

    @NotNull(message = "Trạng thái xử lý cảnh báo không được để trống")
    private ReviewStatus reviewStatus;

    private String reviewNote;

    public enum ReviewStatus {
        REVIEWED,
        DISMISSED
    }
}
