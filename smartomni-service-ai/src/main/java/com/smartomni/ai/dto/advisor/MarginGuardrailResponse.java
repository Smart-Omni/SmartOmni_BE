package com.smartomni.ai.dto.advisor;

import java.math.BigDecimal;
import java.util.List;

/**
 * Pre-sale margin guardrail request and response using SKU {@code cost_price}
 * and average marketplace fee rate from {@code order_finance_snapshots}.
 */
public record MarginGuardrailResponse(
        BigDecimal discountPercent,
        BigDecimal avgPlatformFeeRatePct,
        String feeRateSource,
        int lossRiskCount,
        int lowMarginCount,
        int missingCostCount,
        List<SkuMarginCheckItem> items
) {
    public record MarginCheckRequest(
            Long skuId,
            BigDecimal discountPercent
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
            String status
    ) {}
}
