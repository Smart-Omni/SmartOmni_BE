package com.smartomni.ai.dto.advisor;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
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
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AdvisorSummary(
            int totalActiveSkus,
            int warningSkuCount,
            int urgentSkuCount,
            long totalSuggestedReorderUnits,
            BigDecimal estimatedReorderCost,
            long unmappedOrderLines,
            long unmappedUnits,
            int upcomingEventCount,
            int mlCoveredSkuCount,
            String activeForecastModelVersion
    ) {
        public AdvisorSummary(
                int totalActiveSkus,
                int warningSkuCount,
                int urgentSkuCount,
                long totalSuggestedReorderUnits,
                BigDecimal estimatedReorderCost,
                long unmappedOrderLines,
                long unmappedUnits,
                int upcomingEventCount
        ) {
            this(totalActiveSkus, warningSkuCount, urgentSkuCount, totalSuggestedReorderUnits,
                    estimatedReorderCost, unmappedOrderLines, unmappedUnits, upcomingEventCount, 0, null);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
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

    @JsonIgnoreProperties(ignoreUnknown = true)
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
            List<String> appliedEventNames,
            String forecastSource,
            String forecastModelVersion,
            Integer forecastLeadTimeDemand
    ) {
        public SkuAdvisorRecommendation(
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
        ) {
            this(skuId, skuCode, name, basePrice, available, onHand, reserved,
                    unitsSold, previousUnits, shopeeUnits, tiktokUnits,
                    baselineVelocity, eventMultiplier, effectiveVelocity, coverDays,
                    leadTimeDays, safetyStockDays, safetyStockUnits, resolvedSafetyUnits,
                    moq, costPrice, configSource, reorderPoint, shortage,
                    suggestedReorderQty, daysPastLeadTime, trendPct, appliedEventNames,
                    null, null, null);
        }
    }
}
