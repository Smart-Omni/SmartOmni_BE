package com.smartomni.ai.dto.calendar;

import java.math.BigDecimal;

public record CalendarDecisionRequest(
        String decision,
        BigDecimal expectedUpliftPct,
        String notes
) {}
