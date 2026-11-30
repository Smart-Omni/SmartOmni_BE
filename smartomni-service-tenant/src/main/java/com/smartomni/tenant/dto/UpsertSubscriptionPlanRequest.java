package com.smartomni.tenant.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.util.Map;

/**
 * UC-29: Request tạo mới hoặc cập nhật định nghĩa gói dịch vụ & feature flags.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class UpsertSubscriptionPlanRequest {

    @NotBlank(message = "Tên gói dịch vụ không được để trống")
    private String name;

    private String description;

    @NotNull(message = "Giá gói dịch vụ không được để trống")
    @Min(value = 0, message = "Giá gói dịch vụ phải lớn hơn hoặc bằng 0")
    private BigDecimal price;

    private String billingInterval;

    @NotNull(message = "Giới hạn số SKU không được để trống")
    @Min(value = 0, message = "Giới hạn số SKU phải lớn hơn hoặc bằng 0")
    private Integer maxSkus;

    @NotNull(message = "Giới hạn số kết nối sàn không được để trống")
    @Min(value = 0, message = "Giới hạn số kết nối sàn phải lớn hơn hoặc bằng 0")
    private Integer maxMarketplaceConnections;

    @NotNull(message = "Giới hạn dung lượng lưu trữ không được để trống")
    @Min(value = 0, message = "Giới hạn dung lượng lưu trữ phải lớn hơn hoặc bằng 0")
    private Integer storageLimitMb;

    private Boolean isActive;

    private Map<String, Boolean> featureFlags;
}
