package com.smartomni.ai.dto.calendar;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Monthly Sales Calendar response combining canonical platform reference events,
 * merchant JOIN/SKIP decisions, shop-owned promotion events, and order-history uplift predictions.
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

    public record UpliftPrediction(
            BigDecimal predictedUpliftPct,
            String confidence,
            String source,
            int sampleEventCount,
            List<String> sampleEventNames,
            BigDecimal baselineDailyUnits,
            BigDecimal estimatedDailyUnits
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
            BigDecimal effectiveUpliftPct,
            UpliftPrediction prediction,
            String appliesTo,
            List<Long> skuIds,
            String details,
            String decision,
            boolean isPast,
            boolean isOngoing
    ) {
        /**
         * Backwards-compatible constructor for tests/callers that do not supply a separate prediction object.
         */
        public CalendarEventItem(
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
        ) {
            this(eventKey, id, templateKey, source, name, platform, kind, eventType,
                    startDate, endDate, discountPercent, expectedUpliftPct, expectedUpliftPct, null,
                    appliesTo, skuIds, details, decision, isPast, isOngoing);
        }
    }
}
