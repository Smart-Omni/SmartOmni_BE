package com.smartomni.ai.dto.advisor;

import java.math.BigDecimal;
import java.time.Instant;

public record PlanningConfigDto(
        Long id,
        Long skuId,
        String skuCode,
        String productName,
        int leadTimeDays,
        int safetyStockDays,
        Integer safetyStockUnits,
        int moq,
        BigDecimal costPrice,
        String configSource,
        Instant updatedAt
) {}
