package com.smartomni.auth.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** POST /api/v1/auth/switch-shop: target shop by subdomain (preferred) or tenant id. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SwitchShopRequest {

    private String subdomain;

    @JsonProperty("tenant_id")
    private Long tenantId;
}
