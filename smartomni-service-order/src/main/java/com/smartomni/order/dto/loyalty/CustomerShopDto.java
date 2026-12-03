package com.smartomni.order.dto.loyalty;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

/** One shop a global customer account has joined, with the customer's loyalty in that shop. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CustomerShopDto {
    private Long tenantId;
    private String subdomain;
    private String name;
    /** No shop logo is stored yet; always null for now. */
    private String logoUrl;
    private String tier;
    private Long points;
    private boolean locked;
    private Instant joinedAt;
}
