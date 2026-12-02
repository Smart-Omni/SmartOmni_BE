package com.smartomni.ai.dto.advisor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Interactive "What-If" campaign simulator request and response.
 * Models hypothetical demand uplift, campaign duration, shared stock depletion,
 * MOQ reorder delta, and per-channel pre-sale margin impact in pure Java without external ML.
 */
public record WhatIfSimulationResponse(
        String platform,
        int periodDays,
        BigDecimal upliftPct,
        int campaignDays,
        BigDecimal discountPercent,
        BigDecimal avgPlatformFeeRatePct,
        BigDecimal shopeeFeeRatePct,
        BigDecimal tiktokFeeRatePct,
        int stockoutRiskCount,
        long totalExtraReorderUnits,
        BigDecimal estimatedExtraCapital,
        List<WhatIfSkuOutcome> items
) {
    public record WhatIfSimulationRequest(
            Long skuId,
            Integer periodDays,
            BigDecimal upliftPct,
            Integer campaignDays,
            BigDecimal discountPercent,
            String platform
    ) {
        public WhatIfSimulationRequest(Long skuId, Integer periodDays, BigDecimal upliftPct,
                                       Integer campaignDays, BigDecimal discountPercent) {
            this(skuId, periodDays, upliftPct, campaignDays, discountPercent, "BOTH");
        }
    }

    public record WhatIfSkuOutcome(
            Long skuId,
            String skuCode,
            String name,
            int available,
            double baselineVelocity,
            double simulatedCampaignVelocity,
            int projectedCampaignUnits,
            Double baselineCoverDays,
            Double simulatedCoverDays,
            LocalDate projectedStockoutDate,
            boolean willStockoutDuringCampaign,
            int baselineReorderQty,
            int simulatedReorderQty,
            int extraReorderUnits,
            BigDecimal estimatedCampaignRevenue,
            BigDecimal estimatedCampaignNetProfit,
            String marginStatus,
            BigDecimal shopeeCampaignRevenue,
            BigDecimal shopeeCampaignNetProfit,
            String shopeeMarginStatus,
            BigDecimal tiktokCampaignRevenue,
            BigDecimal tiktokCampaignNetProfit,
            String tiktokMarginStatus
    ) {}
}
