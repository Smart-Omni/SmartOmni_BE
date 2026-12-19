package com.smartomni.ai.dto.forecast;

import java.time.LocalDate;
import java.util.List;

public record ForecastTrainRequest(
        Long tenantId,
        int horizonDays,
        int backtestDays,
        LocalDate asOfDate,
        List<LocalDate> campaignDates,
        List<SkuMetadata> skus,
        List<DailySaleRecord> dailySales
) {
    public record SkuMetadata(
            Long skuId,
            double basePrice,
            int availableStock,
            int leadTimeDays,
            int safetyStockDays,
            Integer safetyStockUnits,
            int moq
    ) {}

    public record DailySaleRecord(
            Long skuId,
            LocalDate date,
            int quantity
    ) {}
}
