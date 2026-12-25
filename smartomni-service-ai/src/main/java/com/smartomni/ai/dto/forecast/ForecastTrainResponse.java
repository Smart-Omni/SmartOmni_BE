package com.smartomni.ai.dto.forecast;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record ForecastTrainResponse(
        String modelVersion,
        String algorithm,
        ForecastMetrics metrics,
        List<FeatureImportanceItem> featureImportance,
        List<BacktestPoint> backtestSeries,
        List<Long> coldStartSkuIds,
        List<SkuForecastPoint> forecasts
) {
    public record ForecastMetrics(
            BigDecimal rmse,
            BigDecimal mae,
            BigDecimal wape,
            BigDecimal baselineRmse,
            BigDecimal baselineMae,
            BigDecimal baselineWape,
            int trainingRows,
            int skuCount,
            int historyDays
    ) {}

    public record FeatureImportanceItem(
            String feature,
            BigDecimal importance
    ) {}

    public record BacktestPoint(
            LocalDate date,
            BigDecimal actual,
            BigDecimal predicted,
            BigDecimal baseline
    ) {}

    public record SkuForecastPoint(
            Long skuId,
            LocalDate forecastDate,
            BigDecimal predictedQuantity,
            Integer recommendedReorderQty
    ) {}
}
