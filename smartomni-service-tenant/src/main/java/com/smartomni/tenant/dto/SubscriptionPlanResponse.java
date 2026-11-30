package com.smartomni.tenant.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

/**
 * UC-29: Thông tin gói dịch vụ kèm feature flags và số lượng Tenant đang sử dụng.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SubscriptionPlanResponse {

    private Long id;
    private String name;
    private String description;
    private BigDecimal price;
    private String billingInterval;
    private Integer maxSkus;
    private Integer maxMarketplaceConnections;
    private Integer storageLimitMb;
    private Boolean isActive;
    private Long affectedTenantsCount;
    private Map<String, Boolean> featureFlags;
    private Instant updatedAt;
}
