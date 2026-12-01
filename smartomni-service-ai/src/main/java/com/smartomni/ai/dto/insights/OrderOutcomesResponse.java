package com.smartomni.ai.dto.insights;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Deterministic Order Outcomes (Cancellations & Returns/Refunds) response for {@code GET /api/v1/ai/insights/outcomes}.
 */
public record OrderOutcomesResponse(
        int periodDays,
        String periodLabel,
        String timezone,
        Instant from,
        Instant to,
        SummaryBlock cancelled,
        AftersalesBlock aftersales,
        List<ReasonBreakdownRow> cancelReasons,
        List<ReasonBreakdownRow> returnReasons,
        List<String> dates
) {
    public record SummaryBlock(
            long total,
            BigDecimal ratePct,
            long shopee,
            long tiktok,
            String topReason,
            List<Long> seriesShopee,
            List<Long> seriesTiktok
    ) {}

    public record AftersalesBlock(
            long total,
            BigDecimal ratePct,
            long shopee,
            long tiktok,
            BigDecimal refunds,
            String topReason,
            List<Long> seriesShopee,
            List<Long> seriesTiktok
    ) {}

    public record ReasonBreakdownRow(
            String label,
            long shopee,
            long tiktok
    ) {}
}
