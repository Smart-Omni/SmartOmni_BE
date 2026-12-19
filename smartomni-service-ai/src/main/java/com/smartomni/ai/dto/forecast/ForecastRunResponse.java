package com.smartomni.ai.dto.forecast;

import java.math.BigDecimal;
import java.time.Instant;

public record ForecastRunResponse(
        Long tenantId,
        Long modelVersionId,
        String versionNumber,
        String algorithm,
        String status,
        boolean activated,
        String rollbackReason,
        BigDecimal rmse,
        BigDecimal mae,
        BigDecimal wape,
        BigDecimal baselineRmse,
        BigDecimal baselineMae,
        BigDecimal baselineWape,
        BigDecimal rmseImprovementPct,
        int trainingRows,
        int skuCount,
        int historyDays,
        int forecastRowCount,
        int coldStartSkuCount,
        Instant trainedAt
) {}
