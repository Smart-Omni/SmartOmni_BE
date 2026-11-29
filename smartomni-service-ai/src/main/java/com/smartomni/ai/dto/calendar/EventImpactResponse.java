package com.smartomni.ai.dto.calendar;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Post-event actual vs. non-event baseline performance comparison.
 */
public record EventImpactResponse(
        String eventKey,
        String eventName,
        String platform,
        LocalDate startDate,
        LocalDate endDate,
        String state,
        String baselineQuality,
        int eventDays,
        int baselineDays,
        BigDecimal eventRevenue,
        long eventOrders,
        long eventUnits,
        BigDecimal eventDailyRevenue,
        BigDecimal baselineDailyRevenue,
        BigDecimal revenueUpliftPct,
        BigDecimal eventDailyOrders,
        BigDecimal baselineDailyOrders,
        BigDecimal ordersUpliftPct,
        List<TopEventSku> topSkus
) {
    public record TopEventSku(
            Long skuId,
            String skuCode,
            String name,
            long units,
            BigDecimal revenue
    ) {}
}
