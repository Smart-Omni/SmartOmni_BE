package com.smartomni.ai.dto.advisor;

import java.math.BigDecimal;

public record UpsertPlanningConfigRequest(
        Integer leadTimeDays,
        Integer safetyStockDays,
        Integer safetyStockUnits,
        Integer moq,
        BigDecimal costPrice
) {}
