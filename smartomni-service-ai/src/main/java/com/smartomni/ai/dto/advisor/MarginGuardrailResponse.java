package com.smartomni.ai.dto.advisor;

import java.math.BigDecimal;
import java.util.List;

/**
 * Per-channel pre-sale margin guardrail request and response using universal SKU {@code cost_price},
 * channel-specific listing prices ({@code product_marketplace_links.platform_price}),
 * and per-platform fee rates from {@code order_finance_snapshots}.
 */
public record MarginGuardrailResponse(
        String platform,
        BigDecimal discountPercent,
        BigDecimal avgPlatformFeeRatePct,
        String feeRateSource,
        BigDecimal shopeeFeeRatePct,
        String shopeeFeeRateSource,
        BigDecimal tiktokFeeRatePct,
        String tiktokFeeRateSource,
        int lossRiskCount,
        int lowMarginCount,
        int safeCount,
        int missingCostCount,
        List<SkuMarginCheckItem> items
) {
    public record MarginCheckRequest(
            Long skuId,
            BigDecimal discountPercent,
            String platform,
            BigDecimal customFeeRatePct
    ) {
        public MarginCheckRequest(Long skuId, BigDecimal discountPercent) {
            this(skuId, discountPercent, "ALL", null);
        }
    }

    public record ChannelMarginDetail(
            String platform,
            BigDecimal listingPrice,
            String priceSource,
            BigDecimal discountedPrice,
            BigDecimal feeRatePct,
            String feeRateSource,
            BigDecimal estimatedFeeAmount,
            BigDecimal netProfitPerUnit,
            BigDecimal netMarginPct,
            BigDecimal maxSafeDiscountPct,
            String status
    ) {}

    public record SkuMarginCheckItem(
            Long skuId,
            String skuCode,
            String name,
            BigDecimal basePrice,
            BigDecimal discountedPrice,
            BigDecimal estimatedFeeAmount,
            BigDecimal costPrice,
            BigDecimal netProfitPerUnit,
            BigDecimal netMarginPct,
            BigDecimal maxSafeDiscountPct,
            String status,
            ChannelMarginDetail shopee,
            ChannelMarginDetail tiktok
    ) {}
}
