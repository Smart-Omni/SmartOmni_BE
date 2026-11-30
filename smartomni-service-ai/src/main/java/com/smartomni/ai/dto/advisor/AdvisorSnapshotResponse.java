package com.smartomni.ai.dto.advisor;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public record AdvisorSnapshotResponse(
        Long id,
        int periodDays,
        int effectiveDays,
        Instant generatedAt,
        int availableHistoryDays,
        boolean insufficientHistory,
        boolean partialHistory,
        String historyErrorCode,
        boolean includeCalendarUplift,
        AdvisorSummary summary,
        List<UpcomingEventSummary> upcomingEvents,
        List<SkuAdvisorRecommendation> products
) {
    public record AdvisorSummary(
            int totalActiveSkus,
            int warningSkuCount,
            int urgentSkuCount,
            long totalSuggestedReorderUnits,
            BigDecimal estimatedReorderCost,
            long unmappedOrderLines,
            long unmappedUnits,
            int upcomingEventCount
    ) {}

    public record UpcomingEventSummary(
            String eventKey,
            String name,
            String platform,
            LocalDate startDate,
            LocalDate endDate,
            String appliesTo,
            List<Long> skuIds,
            BigDecimal upliftPct,
            String upliftSource
    ) {}

    public record SkuAdvisorRecommendation(
            Long skuId,
            String skuCode,
            String name,
            BigDecimal basePrice,
            int available,
            int onHand,
            int reserved,
            long unitsSold,
            long previousUnits,
            long shopeeUnits,
            long tiktokUnits,
            double baselineVelocity,
            double eventMultiplier,
            double effectiveVelocity,
            Double coverDays,
            int leadTimeDays,
            int safetyStockDays,
            Integer safetyStockUnits,
            int resolvedSafetyUnits,
            int moq,
            BigDecimal costPrice,
            String configSource,
            int reorderPoint,
            int shortage,
            int suggestedReorderQty,
            Double daysPastLeadTime,
            Double trendPct,
            List<String> appliedEventNames
    ) {}
}
