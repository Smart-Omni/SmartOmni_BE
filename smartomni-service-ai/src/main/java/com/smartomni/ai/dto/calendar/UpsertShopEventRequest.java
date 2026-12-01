package com.smartomni.ai.dto.calendar;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record UpsertShopEventRequest(
        String name,
        String platform,
        String eventType,
        LocalDate startDate,
        LocalDate endDate,
        BigDecimal discountPercent,
        BigDecimal expectedUpliftPct,
        String appliesTo,
        List<Long> skuIds,
        String details
) {}
