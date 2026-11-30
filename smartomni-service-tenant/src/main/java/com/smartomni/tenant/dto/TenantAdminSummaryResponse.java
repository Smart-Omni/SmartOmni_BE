package com.smartomni.tenant.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * UC-25: Thông tin tổng quan Tenant kèm số liệu sử dụng tài nguyên dành cho Super Admin.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TenantAdminSummaryResponse {

    private Long id;
    private String name;
    private String subdomain;
    private String status;
    private Long planId;
    private String planName;
    private Integer skuCount;
    private Long orderCount;
    private Integer marketplaceConnectionsCount;
    private Integer storageUsedMb;
    private String lockedReason;
    private Instant lockedAt;
    private Instant createdAt;
}
