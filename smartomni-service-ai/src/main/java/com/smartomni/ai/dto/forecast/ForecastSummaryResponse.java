package com.smartomni.ai.dto.forecast;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public record ForecastSummaryResponse(
        boolean hasActiveModel,
        boolean stale,
        int staleThresholdDays,
        Long modelVersionId,
        String versionNumber,
        String algorithm,
        String status,
        Instant trainedAt,
        BigDecimal rmse,
        BigDecimal mae,
        BigDecimal wape,
        BigDecimal accuracyPct,
        BigDecimal baselineRmse,
        BigDecimal baselineMae,
        BigDecimal baselineWape,
        BigDecimal rmseImprovementPct,
        Integer trainingRows,
        Integer skuCount,
        Integer historyDays,
        List<ForecastTrainResponse.FeatureImportanceItem> featureImportance,
        List<ForecastTrainResponse.BacktestPoint> backtestSeries,
        LatestAttemptSummary latestAttempt
) {
    public record LatestAttemptSummary(
            Long modelVersionId,
            String versionNumber,
            String status,
            String rollbackReason,
            BigDecimal rmse,
            BigDecimal baselineRmse,
            Instant trainedAt
    ) {}
}
