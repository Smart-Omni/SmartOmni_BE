package com.smartomni.ai.dto.calendar;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Monthly Sales Calendar response combining canonical platform reference events,
 * merchant JOIN/SKIP decisions, and shop-owned promotion events.
 */
public record CalendarMonthResponse(
        int year,
        int month,
        String timezone,
        List<SeasonNote> seasonNotes,
        List<CalendarEventItem> events
) {
    public record SeasonNote(
            String eventKey,
            String templateKey,
            String name,
            String platform,
            LocalDate startDate,
            LocalDate endDate,
            String kind
    ) {}

    public record CalendarEventItem(
            String eventKey,
            Long id,
            String templateKey,
            String source,
            String name,
            String platform,
            String kind,
            String eventType,
            LocalDate startDate,
            LocalDate endDate,
            BigDecimal discountPercent,
            BigDecimal expectedUpliftPct,
            String appliesTo,
            List<Long> skuIds,
            String details,
            String decision,
            boolean isPast,
            boolean isOngoing
    ) {}
}
