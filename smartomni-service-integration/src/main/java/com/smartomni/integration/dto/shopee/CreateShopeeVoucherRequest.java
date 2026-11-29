package com.smartomni.integration.dto.shopee;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;

/** Request payload for creating a Shopee shop voucher through v2.voucher.add_voucher. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CreateShopeeVoucherRequest {
    private String voucherName;
    /** 1-5 alphanumeric characters [A-Za-z0-9]. */
    private String voucherCode;
    /** 1 = fixed amount (VND), 2 = percentage discount. Defaults to 2. */
    private Integer rewardType;
    /** Whole-number discount percentage (1..100) when rewardType = 2. */
    private Integer percentage;
    /** Fixed discount amount in VND when rewardType = 1. */
    private BigDecimal discountAmount;
    /** Optional minimum basket spend in VND (default 0). */
    private BigDecimal minBasketPrice;
    /** Optional maximum discount cap in VND when rewardType = 2 (null/0 = uncapped). */
    private BigDecimal maxPrice;
    /** Maximum redemptions (>= 1, default 100). */
    private Integer usageQuantity;
    /** "public" ([1]) or "private" ([]); defaults to "public". */
    private String visibility;
    private Instant startTime;
    private Instant endTime;
}
