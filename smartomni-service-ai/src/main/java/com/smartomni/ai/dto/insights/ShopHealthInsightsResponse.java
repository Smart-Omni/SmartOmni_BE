package com.smartomni.ai.dto.insights;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Deterministic Shop Health response for {@code GET /api/v1/ai/insights/health}.
 * Shopee compliance metrics strictly mirror Shopee AccountHealth API (no SQL fallback).
 * TikTok metrics are diagnostic estimates from synced Order/Cancellation data.
 */
public record ShopHealthInsightsResponse(
        Instant updatedAt,
        String timezone,
        int totalDueSoon,
        ShopeeHealthBlock shopee,
        TiktokHealthBlock tiktok
) {
    public record ShopeeHealthBlock(
            String state,
            String unavailableReason,
            boolean connected,
            String quarterLabel,
            String weekLabel,
            Integer overallRating,
            Integer penaltyPoints,
            List<PenaltyEvent> penaltyEvents,
            List<PunishmentSummary> ongoingPunishments,
            RateMetric lsr,
            RateMetric nfr,
            int dueSoon,
            int lateOrdersCount
    ) {}

    public record PenaltyEvent(
            long referenceId,
            int violationType,
            String label,
            int points,
            long issueTimeEpochSec
    ) {}

    public record PunishmentSummary(
            long referenceId,
            int punishmentType,
            long startTimeEpochSec,
            long endTimeEpochSec
    ) {}

    public record RateMetric(
            String state,
            BigDecimal currentPeriod,
            BigDecimal lastPeriod,
            BigDecimal targetValue,
            String targetComparator,
            Integer affectedCount
    ) {}

    public record TiktokHealthBlock(
            String state,
            String unavailableReason,
            boolean connected,
            String windowLabel,
            long checkedOrders,
            BigDecimal estimatedLdr,
            long lateDispatchCount,
            String sfcrState,
            BigDecimal estimatedSfcr,
            long sfcrOrders,
            String collectionDelayState,
            BigDecimal collectionDelayRate,
            long lateCollectionCount,
            int dueSoon
    ) {}
}
