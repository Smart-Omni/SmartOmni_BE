package com.smartomni.integration.dto.shopee;

import java.math.BigDecimal;
import java.util.List;

public record ShopeeAccountHealthDto(
        String state,
        String unavailableReason,
        Integer overallRating,
        Integer fulfillmentFailed,
        Integer listingFailed,
        Integer customerServiceFailed,
        List<MetricItem> metrics,
        List<PenaltyRecord> penaltyPoints,
        int totalPenaltyPoints,
        List<PunishmentRecord> ongoingPunishments,
        List<LateOrderRecord> lateOrders,
        int totalLateOrders
) {
    public record MetricItem(
            long metricId,
            int metricType,
            String metricName,
            BigDecimal currentPeriod,
            BigDecimal lastPeriod,
            int unit,
            BigDecimal targetValue,
            String targetComparator,
            Integer affectedCount
    ) {}

    public record PenaltyRecord(
            long referenceId,
            int violationType,
            int originalPointNum,
            int latestPointNum,
            long issueTime
    ) {}

    public record PunishmentRecord(
            long referenceId,
            int punishmentType,
            int reason,
            long issueTime,
            long startTime,
            long endTime,
            Integer listingLimit,
            String orderLimit
    ) {}

    public record LateOrderRecord(
            String orderSn,
            long shippingDeadline,
            int lateByDays
    ) {}

    public static ShopeeAccountHealthDto unavailable(String reason) {
        return new ShopeeAccountHealthDto(
                "UNAVAILABLE", reason,
                null, null, null, null,
                List.of(), List.of(), 0, List.of(), List.of(), 0
        );
    }
}
