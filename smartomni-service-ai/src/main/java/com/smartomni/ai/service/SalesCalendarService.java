package com.smartomni.ai.service;

import com.smartomni.ai.client.MarketplacePromoInternalClient;
import com.smartomni.ai.client.MarketplacePromoInternalClient.LivePromotionItem;
import com.smartomni.ai.dto.calendar.CalendarDecisionRequest;
import com.smartomni.ai.dto.calendar.CalendarMonthResponse;
import com.smartomni.ai.dto.calendar.CalendarMonthResponse.CalendarEventItem;
import com.smartomni.ai.dto.calendar.CalendarMonthResponse.SeasonNote;
import com.smartomni.ai.dto.calendar.CalendarMonthResponse.UpliftPrediction;
import com.smartomni.ai.dto.calendar.EventImpactResponse;
import com.smartomni.ai.dto.calendar.EventImpactResponse.TopEventSku;
import com.smartomni.ai.dto.calendar.UpsertShopEventRequest;
import com.smartomni.ai.service.PlatformCampaignCatalog.TemplateEvent;
import com.smartomni.common.exception.BusinessException;
import com.smartomni.common.exception.ResourceNotFoundException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Multi-tenant Sales Calendar ("Lịch sale & sự kiện") service.
 * Stores shop-owned promotion events in {@code promotion_events}/{@code promotion_items}
 * and merchant JOIN/SKIP decisions on canonical platform templates in {@code sales_calendar_decisions}.
 */
@Service
public class SalesCalendarService {

    static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final BigDecimal MAX_UPLIFT = new BigDecimal("500");
    private static final BigDecimal MAX_PREDICTED_UPLIFT = new BigDecimal("200.0");
    private static final BigDecimal DEFAULT_SHOP_COLD_START_UPLIFT = new BigDecimal("30.0");
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private final NamedParameterJdbcTemplate jdbc;
    private final PlatformCampaignCatalog catalog;
    private final MarketplacePromoInternalClient promoInternalClient;
    private final Clock clock;

    @Autowired
    public SalesCalendarService(NamedParameterJdbcTemplate jdbc,
                                PlatformCampaignCatalog catalog,
                                MarketplacePromoInternalClient promoInternalClient) {
        this(jdbc, catalog, promoInternalClient, Clock.systemUTC());
    }

    SalesCalendarService(NamedParameterJdbcTemplate jdbc, PlatformCampaignCatalog catalog, Clock clock) {
        this(jdbc, catalog, null, clock);
    }

    SalesCalendarService(NamedParameterJdbcTemplate jdbc,
                         PlatformCampaignCatalog catalog,
                         MarketplacePromoInternalClient promoInternalClient,
                         Clock clock) {
        this.jdbc = jdbc;
        this.catalog = catalog;
        this.promoInternalClient = promoInternalClient;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public CalendarMonthResponse getMonth(Long tenantId, int year, int month) {
        requireTenant(tenantId);
        if (year < 2000 || year > 2100 || month < 1 || month > 12) {
            throw new BusinessException("Tháng hoặc năm không hợp lệ", HttpStatus.BAD_REQUEST, "INVALID_CALENDAR_PERIOD");
        }

        LocalDate today = todayVn();
        LocalDate monthStart = LocalDate.of(year, month, 1);
        LocalDate monthEnd = monthStart.withDayOfMonth(monthStart.lengthOfMonth());

        UpliftPredictorContext predictorCtx = buildUpliftPredictorContext(tenantId, today);
        Map<String, DecisionRow> decisions = loadDecisionsByRange(tenantId, monthStart, monthEnd);
        List<CalendarEventItem> items = new ArrayList<>();

        for (TemplateEvent tpl : catalog.platformEvents(year)) {
            if (tpl.endDate().isBefore(monthStart) || tpl.startDate().isAfter(monthEnd)) {
                continue;
            }
            DecisionRow dec = decisions.get(tpl.templateKey());
            items.add(toPlatformItem(tpl, dec, today, predictorCtx));
        }

        List<CalendarEventItem> shopEvents = loadShopEvents(tenantId, monthStart, monthEnd, today, predictorCtx);
        items.addAll(shopEvents);
        items.addAll(loadLiveMarketplaceOverlay(tenantId, monthStart, monthEnd, today));
        items.sort(Comparator.comparing(CalendarEventItem::startDate)
                .thenComparing(e -> "platform".equals(e.source()) ? 0 : ("shop".equals(e.source()) ? 1 : 2))
                .thenComparing(CalendarEventItem::name));

        List<SeasonNote> notes = catalog.seasonNotes(year, month);
        return new CalendarMonthResponse(year, month, VN_ZONE.getId(), notes, items);
    }

    private List<CalendarEventItem> loadLiveMarketplaceOverlay(Long tenantId, LocalDate monthStart, LocalDate monthEnd, LocalDate today) {
        if (promoInternalClient == null) {
            return List.of();
        }
        List<LivePromotionItem> livePromos = promoInternalClient.fetchLivePromotions(tenantId);
        if (livePromos == null || livePromos.isEmpty()) {
            return List.of();
        }
        List<CalendarEventItem> out = new ArrayList<>();
        for (LivePromotionItem p : livePromos) {
            if ("VOUCHER".equalsIgnoreCase(p.promoType()) || "COUPON".equalsIgnoreCase(p.promoType())) {
                continue;
            }
            LocalDate s = p.startTime() != null ? p.startTime().atZone(VN_ZONE).toLocalDate() : today;
            LocalDate e = p.endTime() != null ? p.endTime().atZone(VN_ZONE).toLocalDate() : s;
            if (e.isBefore(s)) e = s;
            if (e.isBefore(monthStart) || s.isAfter(monthEnd)) {
                continue;
            }
            String kind = p.livestream() ? "Livestream sàn" : "Khuyến mãi sàn";
            String details = "Đồng bộ chỉ đọc từ sàn";
            out.add(new CalendarEventItem(
                    "live:" + p.externalKey(),
                    null,
                    null,
                    "marketplace_live",
                    p.name() != null && !p.name().isBlank() ? p.name() : kind,
                    p.platform() != null ? p.platform() : "SHOPEE",
                    kind,
                    p.promoType(),
                    s,
                    e,
                    p.discountPercent(),
                    null,
                    "ALL",
                    List.of(),
                    details,
                    "JOIN",
                    e.isBefore(today),
                    !today.isBefore(s) && !today.isAfter(e)
            ));
        }
        return out;
    }

    @Transactional
    public CalendarEventItem createShopEvent(Long tenantId, Long userId, UpsertShopEventRequest req) {
        requireTenant(tenantId);
        ValidatedShopEvent validated = validateShopEvent(tenantId, req);

        String sql = """
                INSERT INTO promotion_events (
                    tenant_id, name, discount_percent, start_date, end_date, applies_to,
                    event_source, platform, event_type, expected_uplift_pct, notes, created_by, updated_by, created_at, updated_at
                ) VALUES (
                    :tenantId, :name, :discountPercent, :startDate, :endDate, CAST(:appliesToDb AS promotion_scope),
                    'shop', :platform, :eventType, :expectedUpliftPct, :notes, :userId, :userId, now(), now()
                )
                """;
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("tenantId", tenantId)
                .addValue("name", validated.name())
                .addValue("discountPercent", validated.discountPercent())
                .addValue("startDate", Date.valueOf(validated.startDate()))
                .addValue("endDate", Date.valueOf(validated.endDate()))
                .addValue("appliesToDb", validated.appliesTo().toLowerCase(Locale.ROOT))
                .addValue("platform", validated.platform())
                .addValue("eventType", validated.eventType())
                .addValue("expectedUpliftPct", validated.expectedUpliftPct())
                .addValue("notes", validated.details())
                .addValue("userId", userId);

        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(sql, params, keyHolder, new String[]{"id"});
        Number key = keyHolder.getKey();
        Long id = key != null ? key.longValue() : null;
        if (id == null) {
            throw new BusinessException("Không thể lưu sự kiện của shop", HttpStatus.INTERNAL_SERVER_ERROR, "EVENT_SAVE_FAILED");
        }

        replacePromotionItems(id, validated.skuIds());
        return loadShopEventById(tenantId, id, todayVn());
    }

    @Transactional
    public CalendarEventItem updateShopEvent(Long tenantId, Long userId, Long id, UpsertShopEventRequest req) {
        requireTenant(tenantId);
        ensureShopEventExists(tenantId, id);
        ValidatedShopEvent validated = validateShopEvent(tenantId, req);

        String sql = """
                UPDATE promotion_events
                SET name = :name,
                    discount_percent = :discountPercent,
                    start_date = :startDate,
                    end_date = :endDate,
                    applies_to = CAST(:appliesToDb AS promotion_scope),
                    platform = :platform,
                    event_type = :eventType,
                    expected_uplift_pct = :expectedUpliftPct,
                    notes = :notes,
                    updated_by = :userId,
                    updated_at = now()
                WHERE id = :id AND tenant_id = :tenantId
                """;
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("id", id)
                .addValue("tenantId", tenantId)
                .addValue("name", validated.name())
                .addValue("discountPercent", validated.discountPercent())
                .addValue("startDate", Date.valueOf(validated.startDate()))
                .addValue("endDate", Date.valueOf(validated.endDate()))
                .addValue("appliesToDb", validated.appliesTo().toLowerCase(Locale.ROOT))
                .addValue("platform", validated.platform())
                .addValue("eventType", validated.eventType())
                .addValue("expectedUpliftPct", validated.expectedUpliftPct())
                .addValue("notes", validated.details())
                .addValue("userId", userId);

        jdbc.update(sql, params);
        replacePromotionItems(id, validated.skuIds());
        return loadShopEventById(tenantId, id, todayVn());
    }

    @Transactional
    public void deleteShopEvent(Long tenantId, Long id) {
        requireTenant(tenantId);
        ensureShopEventExists(tenantId, id);
        // fk_pi_promotion has no ON DELETE CASCADE — clear child rows first
        jdbc.update("DELETE FROM promotion_items WHERE promotion_id = :id",
                new MapSqlParameterSource("id", id));
        jdbc.update("DELETE FROM promotion_events WHERE id = :id AND tenant_id = :tenantId",
                new MapSqlParameterSource().addValue("id", id).addValue("tenantId", tenantId));
    }

    @Transactional
    public CalendarEventItem upsertDecision(Long tenantId, Long userId, String templateKey, CalendarDecisionRequest req) {
        requireTenant(tenantId);
        TemplateEvent tpl = catalog.findByTemplateKey(templateKey)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy mốc chiến dịch sàn: " + templateKey));

        if (req == null || req.decision() == null || req.decision().isBlank()) {
            throw new BusinessException("Quyết định tham gia là bắt buộc (JOIN hoặc SKIP)", HttpStatus.BAD_REQUEST, "INVALID_DECISION");
        }
        String normalized = req.decision().trim().toUpperCase(Locale.ROOT);
        if ("CLEAR".equals(normalized)) {
            clearDecision(tenantId, templateKey);
            LocalDate today = todayVn();
            return toPlatformItem(tpl, null, today, buildUpliftPredictorContext(tenantId, today));
        }
        if (!"JOIN".equals(normalized) && !"SKIP".equals(normalized)) {
            throw new BusinessException("Quyết định phải là JOIN, SKIP hoặc CLEAR", HttpStatus.BAD_REQUEST, "INVALID_DECISION");
        }
        BigDecimal uplift = validateOptionalRange(req.expectedUpliftPct(), BigDecimal.ZERO, MAX_UPLIFT,
                "Mức tăng dự kiến phải nằm trong 0% – 500%");
        String notes = trimToNull(req.notes(), 500);

        String sql = """
                INSERT INTO sales_calendar_decisions (
                    tenant_id, template_key, event_year, event_name, platform, start_date, end_date,
                    decision, expected_uplift_pct, notes, decided_by, created_at, updated_at
                ) VALUES (
                    :tenantId, :templateKey, :eventYear, :eventName, :platform, :startDate, :endDate,
                    :decision, :expectedUpliftPct, :notes, :userId, now(), now()
                )
                ON CONFLICT (tenant_id, template_key) DO UPDATE SET
                    decision = EXCLUDED.decision,
                    expected_uplift_pct = EXCLUDED.expected_uplift_pct,
                    notes = EXCLUDED.notes,
                    decided_by = EXCLUDED.decided_by,
                    updated_at = now()
                """;
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("tenantId", tenantId)
                .addValue("templateKey", tpl.templateKey())
                .addValue("eventYear", tpl.startDate().getYear())
                .addValue("eventName", tpl.name())
                .addValue("platform", tpl.platform())
                .addValue("startDate", Date.valueOf(tpl.startDate()))
                .addValue("endDate", Date.valueOf(tpl.endDate()))
                .addValue("decision", normalized)
                .addValue("expectedUpliftPct", uplift)
                .addValue("notes", notes)
                .addValue("userId", userId);
        jdbc.update(sql, params);

        DecisionRow row = new DecisionRow(tpl.templateKey(), normalized, uplift, notes);
        LocalDate today = todayVn();
        return toPlatformItem(tpl, row, today, buildUpliftPredictorContext(tenantId, today));
    }

    @Transactional
    public void clearDecision(Long tenantId, String templateKey) {
        requireTenant(tenantId);
        jdbc.update("DELETE FROM sales_calendar_decisions WHERE tenant_id = :tenantId AND template_key = :templateKey",
                new MapSqlParameterSource().addValue("tenantId", tenantId).addValue("templateKey", templateKey));
    }

    @Transactional(readOnly = true)
    public EventImpactResponse computeEventImpact(Long tenantId, String eventKey) {
        requireTenant(tenantId);
        CalendarEventItem target = resolveEventByKey(tenantId, eventKey);
        LocalDate today = todayVn();

        if (target.startDate().isAfter(today)) {
            return new EventImpactResponse(
                    target.eventKey(), target.name(), target.platform(), target.startDate(), target.endDate(),
                    "UPCOMING_NO_DATA", "NONE", 0, 0,
                    BigDecimal.ZERO, 0, 0,
                    BigDecimal.ZERO, BigDecimal.ZERO, null,
                    BigDecimal.ZERO, BigDecimal.ZERO, null,
                    List.of()
            );
        }

        LocalDate effectiveEnd = target.endDate().isAfter(today) ? today : target.endDate();
        int eventDays = (int) ChronoUnit.DAYS.between(target.startDate(), effectiveEnd) + 1;

        LocalDate searchStart = target.startDate().minusDays(30);
        LocalDate searchEnd = target.startDate().minusDays(1);
        Set<LocalDate> otherEventDays = collectOtherActiveEventDates(tenantId, searchStart, searchEnd, target.eventKey());

        List<LocalDate> baselineDates = new ArrayList<>();
        LocalDate cursor = searchEnd;
        while (!cursor.isBefore(searchStart) && baselineDates.size() < 14) {
            if (!otherEventDays.contains(cursor)) {
                baselineDates.add(cursor);
            }
            cursor = cursor.minusDays(1);
        }
        String baselineQuality = "CLEAN";
        if (baselineDates.size() < 3) {
            baselineQuality = "PARTIAL";
            baselineDates.clear();
            for (int i = 1; i <= 14; i++) {
                baselineDates.add(target.startDate().minusDays(i));
            }
        }
        Set<LocalDate> baselineSet = new HashSet<>(baselineDates);
        LocalDate earliestQueryDate = baselineDates.stream().min(LocalDate::compareTo).orElse(target.startDate().minusDays(14));

        Instant queryFrom = earliestQueryDate.atStartOfDay(VN_ZONE).toInstant();
        Instant queryTo = effectiveEnd.plusDays(1).atStartOfDay(VN_ZONE).toInstant();

        Map<LocalDate, DailyOrderStats> dailyStats = loadDailyOrderStats(
                tenantId, target.platform(), target.appliesTo(), target.skuIds(), queryFrom, queryTo);

        BigDecimal eventRev = BigDecimal.ZERO;
        long eventOrders = 0;
        long eventUnits = 0;
        LocalDate d = target.startDate();
        while (!d.isAfter(effectiveEnd)) {
            DailyOrderStats st = dailyStats.get(d);
            if (st != null) {
                eventRev = eventRev.add(st.revenue());
                eventOrders += st.orders();
                eventUnits += st.units();
            }
            d = d.plusDays(1);
        }

        BigDecimal baselineRev = BigDecimal.ZERO;
        long baselineOrders = 0;
        for (LocalDate bd : baselineSet) {
            DailyOrderStats st = dailyStats.get(bd);
            if (st != null) {
                baselineRev = baselineRev.add(st.revenue());
                baselineOrders += st.orders();
            }
        }

        int baselineDays = baselineSet.size();
        BigDecimal eventDailyRev = eventRev.divide(BigDecimal.valueOf(eventDays), 0, RoundingMode.HALF_UP);
        BigDecimal baselineDailyRev = baselineDays > 0
                ? baselineRev.divide(BigDecimal.valueOf(baselineDays), 0, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;
        BigDecimal eventDailyOrders = BigDecimal.valueOf(eventOrders)
                .divide(BigDecimal.valueOf(eventDays), 2, RoundingMode.HALF_UP);
        BigDecimal baselineDailyOrders = baselineDays > 0
                ? BigDecimal.valueOf(baselineOrders).divide(BigDecimal.valueOf(baselineDays), 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;

        BigDecimal revenueUpliftPct = baselineDailyRev.compareTo(BigDecimal.ZERO) > 0
                ? eventDailyRev.subtract(baselineDailyRev).multiply(HUNDRED).divide(baselineDailyRev, 1, RoundingMode.HALF_UP)
                : null;
        BigDecimal ordersUpliftPct = baselineDailyOrders.compareTo(BigDecimal.ZERO) > 0
                ? eventDailyOrders.subtract(baselineDailyOrders).multiply(HUNDRED).divide(baselineDailyOrders, 1, RoundingMode.HALF_UP)
                : null;

        Instant eventFrom = target.startDate().atStartOfDay(VN_ZONE).toInstant();
        Instant eventTo = effectiveEnd.plusDays(1).atStartOfDay(VN_ZONE).toInstant();
        List<TopEventSku> topSkus = loadTopEventSkus(tenantId, target.platform(), target.appliesTo(), target.skuIds(), eventFrom, eventTo);

        String state = (baselineDailyRev.compareTo(BigDecimal.ZERO) == 0 && eventOrders == 0)
                ? "INSUFFICIENT_BASELINE"
                : "AVAILABLE";

        return new EventImpactResponse(
                target.eventKey(), target.name(), target.platform(), target.startDate(), target.endDate(),
                state, baselineQuality, eventDays, baselineDays,
                eventRev, eventOrders, eventUnits,
                eventDailyRev, baselineDailyRev, revenueUpliftPct,
                eventDailyOrders, baselineDailyOrders, ordersUpliftPct,
                topSkus
        );
    }

    /**
     * Loads all active events for forecasting/AI context: JOINed platform campaigns + all shop events
     * overlapping [from, to].
     */
    @Transactional(readOnly = true)
    public List<CalendarEventItem> loadActiveEventsInRange(Long tenantId, LocalDate from, LocalDate to) {
        requireTenant(tenantId);
        LocalDate today = todayVn();
        UpliftPredictorContext predictorCtx = buildUpliftPredictorContext(tenantId, today);
        return loadActiveEventsInRangeInternal(tenantId, from, to, today, predictorCtx);
    }

    private List<CalendarEventItem> loadActiveEventsInRangeInternal(Long tenantId, LocalDate from, LocalDate to,
                                                                    LocalDate today, UpliftPredictorContext predictorCtx) {
        List<CalendarEventItem> out = new ArrayList<>();

        String decSql = """
                SELECT template_key, event_name, platform, start_date, end_date, decision, expected_uplift_pct, notes
                FROM sales_calendar_decisions
                WHERE tenant_id = :tenantId
                  AND decision = 'JOIN'
                  AND start_date <= :to
                  AND end_date >= :from
                ORDER BY start_date ASC
                """;
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("tenantId", tenantId)
                .addValue("from", Date.valueOf(from))
                .addValue("to", Date.valueOf(to));

        jdbc.query(decSql, params, rs -> {
            String tplKey = rs.getString("template_key");
            LocalDate s = rs.getDate("start_date").toLocalDate();
            LocalDate e = rs.getDate("end_date").toLocalDate();
            TemplateEvent tpl = catalog.findByTemplateKey(tplKey).orElse(null);
            BigDecimal manualOverride = rs.getBigDecimal("expected_uplift_pct");
            String kind = tpl != null ? tpl.kind() : "Lịch sàn";
            BigDecimal coldStart = tpl != null ? tpl.defaultUpliftPct() : DEFAULT_SHOP_COLD_START_UPLIFT;
            UpliftPrediction pred = predictorCtx != null
                    ? predictForEvent("platform", tplKey, kind, null, coldStart, predictorCtx)
                    : null;
            BigDecimal effective = manualOverride != null
                    ? manualOverride
                    : (pred != null ? pred.predictedUpliftPct() : coldStart);
            out.add(new CalendarEventItem(
                    "platform:" + tplKey, null, tplKey, "platform",
                    rs.getString("event_name"),
                    rs.getString("platform"),
                    kind,
                    null, s, e, null, manualOverride, effective, pred,
                    "ALL", List.of(),
                    rs.getString("notes"),
                    "JOIN",
                    e.isBefore(today),
                    !today.isBefore(s) && !today.isAfter(e)
            ));
        });

        out.addAll(loadShopEvents(tenantId, from, to, today, predictorCtx));
        out.sort(Comparator.comparing(CalendarEventItem::startDate));
        return out;
    }

    /**
     * Computes average historical revenue uplift (%) by event source/kind across past 180 days (clamped [0, 200]).
     */
    @Transactional(readOnly = true)
    public Map<String, BigDecimal> computeHistoricalUpliftBenchmarks(Long tenantId) {
        requireTenant(tenantId);
        LocalDate today = todayVn();
        List<CalendarEventItem> pastEvents = loadActiveEventsInRange(tenantId, today.minusDays(180), today.minusDays(1))
                .stream()
                .filter(CalendarEventItem::isPast)
                .toList();

        Map<String, List<BigDecimal>> grouped = new HashMap<>();
        for (CalendarEventItem ev : pastEvents) {
            try {
                EventImpactResponse impact = computeEventImpact(tenantId, ev.eventKey());
                if ("AVAILABLE".equals(impact.state()) && impact.revenueUpliftPct() != null) {
                    BigDecimal clamped = impact.revenueUpliftPct()
                            .max(BigDecimal.ZERO)
                            .min(new BigDecimal("200"));
                    String bucket = "shop".equals(ev.source())
                            ? "shop:" + (ev.eventType() != null ? ev.eventType() : "other")
                            : "platform:" + (ev.kind() != null ? ev.kind() : "Lịch sàn");
                    grouped.computeIfAbsent(bucket, k -> new ArrayList<>()).add(clamped);
                }
            } catch (Exception ignored) {
                // Ignore events whose baseline cannot be computed
            }
        }

        Map<String, BigDecimal> averages = new HashMap<>();
        grouped.forEach((k, values) -> {
            BigDecimal sum = values.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
            averages.put(k, sum.divide(BigDecimal.valueOf(values.size()), 1, RoundingMode.HALF_UP));
        });
        return averages;
    }

    private CalendarEventItem resolveEventByKey(Long tenantId, String eventKey) {
        if (eventKey == null || eventKey.isBlank()) {
            throw new BusinessException("Thiếu mã sự kiện", HttpStatus.BAD_REQUEST, "INVALID_EVENT_KEY");
        }
        LocalDate today = todayVn();
        if (eventKey.startsWith("platform:")) {
            String tplKey = eventKey.substring("platform:".length());
            TemplateEvent tpl = catalog.findByTemplateKey(tplKey)
                    .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy sự kiện sàn: " + tplKey));
            DecisionRow dec = loadDecisionByKey(tenantId, tplKey);
            return toPlatformItem(tpl, dec, today);
        }
        if (eventKey.startsWith("shop:")) {
            long id;
            try {
                id = Long.parseLong(eventKey.substring("shop:".length()));
            } catch (NumberFormatException ex) {
                throw new BusinessException("Mã sự kiện shop không hợp lệ", HttpStatus.BAD_REQUEST, "INVALID_EVENT_KEY");
            }
            return loadShopEventById(tenantId, id, today);
        }
        // Also accept raw templateKey as convenience
        return catalog.findByTemplateKey(eventKey)
                .map(tpl -> toPlatformItem(tpl, loadDecisionByKey(tenantId, tpl.templateKey()), today))
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy sự kiện: " + eventKey));
    }

    private Set<LocalDate> collectOtherActiveEventDates(Long tenantId, LocalDate from, LocalDate to, String excludeKey) {
        Set<LocalDate> days = new HashSet<>();
        for (CalendarEventItem ev : loadActiveEventsInRangeInternal(tenantId, from, to, todayVn(), null)) {
            if (ev.eventKey().equals(excludeKey)) {
                continue;
            }
            LocalDate start = ev.startDate().isBefore(from) ? from : ev.startDate();
            LocalDate end = ev.endDate().isAfter(to) ? to : ev.endDate();
            LocalDate c = start;
            while (!c.isAfter(end)) {
                days.add(c);
                c = c.plusDays(1);
            }
        }
        return days;
    }

    private Map<LocalDate, DailyOrderStats> loadDailyOrderStats(Long tenantId, String platform, String appliesTo,
                                                                List<Long> skuIds, Instant from, Instant to) {
        boolean skuScoped = "SKU".equalsIgnoreCase(appliesTo) && skuIds != null && !skuIds.isEmpty();
        String platformFilter = platformSqlFilter(platform);

        String sql;
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("tenantId", tenantId)
                .addValue("from", Timestamp.from(from))
                .addValue("to", Timestamp.from(to));
        if (!platformFilter.isEmpty()) {
            params.addValue("platform", platformFilter);
        }

        if (skuScoped) {
            params.addValue("skuIds", skuIds);
            sql = """
                    SELECT (COALESCE(o.marketplace_created_at, o.created_at) AT TIME ZONE 'Asia/Ho_Chi_Minh')::date AS vn_date,
                           COUNT(DISTINCT o.id) AS order_cnt,
                           COALESCE(SUM(COALESCE(oi.quantity, 0)), 0) AS unit_cnt,
                           COALESCE(SUM(COALESCE(oi.merchandise_value, COALESCE(oi.unit_price, 0) * COALESCE(oi.quantity, 0))), 0) AS rev
                    FROM order_items oi
                    JOIN orders o ON o.id = oi.order_id AND o.tenant_id = oi.tenant_id
                    WHERE oi.tenant_id = :tenantId
                      AND oi.sku_id IN (:skuIds)
                      AND LOWER(o.status::text) NOT IN ('cancelled', 'pending')
                      AND COALESCE(o.marketplace_created_at, o.created_at) >= :from
                      AND COALESCE(o.marketplace_created_at, o.created_at) < :to
                    """ + (platformFilter.isEmpty() ? "" : "  AND LOWER(o.platform::text) = :platform\n") + """
                    GROUP BY vn_date
                    """;
        } else {
            sql = """
                    SELECT (COALESCE(o.marketplace_created_at, o.created_at) AT TIME ZONE 'Asia/Ho_Chi_Minh')::date AS vn_date,
                           COUNT(o.id) AS order_cnt,
                           COALESCE(SUM(COALESCE(item_agg.units, 0)), 0) AS unit_cnt,
                           COALESCE(SUM(COALESCE(o.merchandise_value,
                               GREATEST(0, COALESCE(o.original_product_price, o.total_amount, 0) - COALESCE(o.seller_discount, 0)))), 0) AS rev
                    FROM orders o
                    LEFT JOIN (
                        SELECT order_id, SUM(COALESCE(quantity, 0)) AS units
                        FROM order_items
                        WHERE tenant_id = :tenantId
                        GROUP BY order_id
                    ) item_agg ON item_agg.order_id = o.id
                    WHERE o.tenant_id = :tenantId
                      AND LOWER(o.status::text) NOT IN ('cancelled', 'pending')
                      AND COALESCE(o.marketplace_created_at, o.created_at) >= :from
                      AND COALESCE(o.marketplace_created_at, o.created_at) < :to
                    """ + (platformFilter.isEmpty() ? "" : "  AND LOWER(o.platform::text) = :platform\n") + """
                    GROUP BY vn_date
                    """;
        }

        Map<LocalDate, DailyOrderStats> result = new HashMap<>();
        jdbc.query(sql, params, rs -> {
            LocalDate date = rs.getDate("vn_date").toLocalDate();
            result.put(date, new DailyOrderStats(
                    rs.getLong("order_cnt"),
                    rs.getLong("unit_cnt"),
                    nz(rs.getBigDecimal("rev"))
            ));
        });
        return result;
    }

    private List<TopEventSku> loadTopEventSkus(Long tenantId, String platform, String appliesTo,
                                               List<Long> skuIds, Instant from, Instant to) {
        boolean skuScoped = "SKU".equalsIgnoreCase(appliesTo) && skuIds != null && !skuIds.isEmpty();
        String platformFilter = platformSqlFilter(platform);

        StringBuilder sql = new StringBuilder("""
                SELECT oi.sku_id,
                       COALESCE(NULLIF(ps.sku_code, ''), NULLIF(oi.seller_sku, ''), NULLIF(oi.external_sku_id, ''), 'UNMAPPED') AS sku_code,
                       COALESCE(NULLIF(TRIM(CONCAT_WS(' · ', p.name, ps.variant_name)), ''), NULLIF(oi.product_name, ''), 'Sản phẩm chưa đối chiếu') AS display_name,
                       COALESCE(SUM(COALESCE(oi.quantity, 0)), 0) AS units,
                       COALESCE(SUM(COALESCE(oi.merchandise_value, COALESCE(oi.unit_price, 0) * COALESCE(oi.quantity, 0))), 0) AS rev
                FROM order_items oi
                JOIN orders o ON o.id = oi.order_id AND o.tenant_id = oi.tenant_id
                LEFT JOIN product_skus ps ON ps.id = oi.sku_id AND ps.tenant_id = oi.tenant_id
                LEFT JOIN products p ON p.id = ps.product_id AND p.tenant_id = oi.tenant_id
                WHERE oi.tenant_id = :tenantId
                  AND LOWER(o.status::text) NOT IN ('cancelled', 'pending')
                  AND COALESCE(o.marketplace_created_at, o.created_at) >= :from
                  AND COALESCE(o.marketplace_created_at, o.created_at) < :to
                """);
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("tenantId", tenantId)
                .addValue("from", Timestamp.from(from))
                .addValue("to", Timestamp.from(to));
        if (!platformFilter.isEmpty()) {
            sql.append("  AND LOWER(o.platform::text) = :platform\n");
            params.addValue("platform", platformFilter);
        }
        if (skuScoped) {
            sql.append("  AND oi.sku_id IN (:skuIds)\n");
            params.addValue("skuIds", skuIds);
        }
        sql.append("""
                GROUP BY oi.sku_id,
                         COALESCE(NULLIF(ps.sku_code, ''), NULLIF(oi.seller_sku, ''), NULLIF(oi.external_sku_id, ''), 'UNMAPPED'),
                         COALESCE(NULLIF(TRIM(CONCAT_WS(' · ', p.name, ps.variant_name)), ''), NULLIF(oi.product_name, ''), 'Sản phẩm chưa đối chiếu')
                ORDER BY rev DESC, units DESC
                LIMIT 5
                """);

        return jdbc.query(sql.toString(), params, (rs, rowNum) -> {
            long rawSkuId = rs.getLong("sku_id");
            Long skuId = rs.wasNull() ? null : rawSkuId;
            return new TopEventSku(skuId, rs.getString("sku_code"), rs.getString("display_name"),
                    rs.getLong("units"), nz(rs.getBigDecimal("rev")));
        });
    }

    private Map<String, DecisionRow> loadDecisionsByRange(Long tenantId, LocalDate from, LocalDate to) {
        String sql = """
                SELECT template_key, decision, expected_uplift_pct, notes
                FROM sales_calendar_decisions
                WHERE tenant_id = :tenantId
                  AND start_date <= :to
                  AND end_date >= :from
                """;
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("tenantId", tenantId)
                .addValue("from", Date.valueOf(from))
                .addValue("to", Date.valueOf(to));
        Map<String, DecisionRow> map = new HashMap<>();
        jdbc.query(sql, params, rs -> {
            String key = rs.getString("template_key");
            map.put(key, new DecisionRow(
                    key,
                    rs.getString("decision"),
                    rs.getBigDecimal("expected_uplift_pct"),
                    rs.getString("notes")
            ));
        });
        return map;
    }

    private DecisionRow loadDecisionByKey(Long tenantId, String templateKey) {
        String sql = """
                SELECT template_key, decision, expected_uplift_pct, notes
                FROM sales_calendar_decisions
                WHERE tenant_id = :tenantId AND template_key = :templateKey
                """;
        List<DecisionRow> rows = jdbc.query(sql,
                new MapSqlParameterSource().addValue("tenantId", tenantId).addValue("templateKey", templateKey),
                (rs, rowNum) -> new DecisionRow(
                        rs.getString("template_key"),
                        rs.getString("decision"),
                        rs.getBigDecimal("expected_uplift_pct"),
                        rs.getString("notes")
                ));
        return rows.isEmpty() ? null : rows.get(0);
    }

    private List<CalendarEventItem> loadShopEvents(Long tenantId, LocalDate from, LocalDate to,
                                                   LocalDate today, UpliftPredictorContext predictorCtx) {
        String sql = """
                SELECT id, name, discount_percent, start_date, end_date, UPPER(applies_to::text) AS applies_to,
                       event_source, platform, event_type, expected_uplift_pct, notes
                FROM promotion_events
                WHERE tenant_id = :tenantId
                  AND start_date <= :to
                  AND end_date >= :from
                ORDER BY start_date ASC, id ASC
                """;
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("tenantId", tenantId)
                .addValue("from", Date.valueOf(from))
                .addValue("to", Date.valueOf(to));

        List<ShopEventRow> rows = jdbc.query(sql, params, (rs, rowNum) -> new ShopEventRow(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getBigDecimal("discount_percent"),
                rs.getDate("start_date").toLocalDate(),
                rs.getDate("end_date").toLocalDate(),
                rs.getString("applies_to"),
                rs.getString("platform"),
                rs.getString("event_type"),
                rs.getBigDecimal("expected_uplift_pct"),
                rs.getString("notes")
        ));
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<Long, List<Long>> skuMap = loadPromotionItemSkus(rows.stream().map(ShopEventRow::id).toList());
        List<CalendarEventItem> out = new ArrayList<>(rows.size());
        for (ShopEventRow r : rows) {
            out.add(toShopItem(r, skuMap.getOrDefault(r.id(), List.of()), today, predictorCtx));
        }
        return out;
    }

    private CalendarEventItem loadShopEventById(Long tenantId, Long id, LocalDate today) {
        String sql = """
                SELECT id, name, discount_percent, start_date, end_date, UPPER(applies_to::text) AS applies_to,
                       event_source, platform, event_type, expected_uplift_pct, notes
                FROM promotion_events
                WHERE id = :id AND tenant_id = :tenantId
                """;
        List<ShopEventRow> rows = jdbc.query(sql,
                new MapSqlParameterSource().addValue("id", id).addValue("tenantId", tenantId),
                (rs, rowNum) -> new ShopEventRow(
                        rs.getLong("id"),
                        rs.getString("name"),
                        rs.getBigDecimal("discount_percent"),
                        rs.getDate("start_date").toLocalDate(),
                        rs.getDate("end_date").toLocalDate(),
                        rs.getString("applies_to"),
                        rs.getString("platform"),
                        rs.getString("event_type"),
                        rs.getBigDecimal("expected_uplift_pct"),
                        rs.getString("notes")
                ));
        if (rows.isEmpty()) {
            throw new ResourceNotFoundException("Không tìm thấy sự kiện shop #" + id);
        }
        Map<Long, List<Long>> skuMap = loadPromotionItemSkus(List.of(id));
        UpliftPredictorContext predictorCtx = buildUpliftPredictorContext(tenantId, today);
        return toShopItem(rows.get(0), skuMap.getOrDefault(id, List.of()), today, predictorCtx);
    }

    private Map<Long, List<Long>> loadPromotionItemSkus(List<Long> promotionIds) {
        if (promotionIds == null || promotionIds.isEmpty()) {
            return Map.of();
        }
        String sql = "SELECT promotion_id, sku_id FROM promotion_items WHERE promotion_id IN (:ids) ORDER BY sku_id ASC";
        Map<Long, List<Long>> map = new LinkedHashMap<>();
        jdbc.query(sql, new MapSqlParameterSource("ids", promotionIds), rs -> {
            long pid = rs.getLong("promotion_id");
            long skuId = rs.getLong("sku_id");
            map.computeIfAbsent(pid, k -> new ArrayList<>()).add(skuId);
        });
        return map;
    }

    private void replacePromotionItems(Long promotionId, List<Long> skuIds) {
        jdbc.update("DELETE FROM promotion_items WHERE promotion_id = :id",
                new MapSqlParameterSource("id", promotionId));
        if (skuIds == null || skuIds.isEmpty()) {
            return;
        }
        String insertSql = """
                INSERT INTO promotion_items (promotion_id, sku_id, created_at, updated_at)
                VALUES (:promotionId, :skuId, now(), now())
                ON CONFLICT (promotion_id, sku_id) DO NOTHING
                """;
        for (Long skuId : skuIds) {
            jdbc.update(insertSql, new MapSqlParameterSource()
                    .addValue("promotionId", promotionId)
                    .addValue("skuId", skuId));
        }
    }

    private void ensureShopEventExists(Long tenantId, Long id) {
        Integer cnt = jdbc.queryForObject(
                "SELECT COUNT(*) FROM promotion_events WHERE id = :id AND tenant_id = :tenantId",
                new MapSqlParameterSource().addValue("id", id).addValue("tenantId", tenantId),
                Integer.class);
        if (cnt == null || cnt == 0) {
            throw new ResourceNotFoundException("Không tìm thấy sự kiện shop #" + id);
        }
    }

    private ValidatedShopEvent validateShopEvent(Long tenantId, UpsertShopEventRequest req) {
        if (req == null) {
            throw new BusinessException("Thiếu thông tin sự kiện", HttpStatus.BAD_REQUEST, "INVALID_EVENT");
        }
        String name = req.name() == null ? "" : req.name().trim();
        if (name.isEmpty() || name.length() > 100) {
            throw new BusinessException("Tên sự kiện bắt buộc và tối đa 100 ký tự", HttpStatus.BAD_REQUEST, "INVALID_EVENT_NAME");
        }
        if (req.startDate() == null) {
            throw new BusinessException("Ngày bắt đầu là bắt buộc", HttpStatus.BAD_REQUEST, "INVALID_EVENT_DATE");
        }
        LocalDate startDate = req.startDate();
        LocalDate endDate = req.endDate() != null ? req.endDate() : startDate;
        if (endDate.isBefore(startDate)) {
            throw new BusinessException("Ngày kết thúc không được trước ngày bắt đầu", HttpStatus.BAD_REQUEST, "INVALID_EVENT_DATE");
        }
        String platform = normalizePlatform(req.platform());
        String eventType = (req.eventType() == null || req.eventType().isBlank())
                ? "Khuyến mãi riêng"
                : req.eventType().trim();
        if (eventType.length() > 64) {
            eventType = eventType.substring(0, 64);
        }
        BigDecimal discount = validateOptionalRange(req.discountPercent(), BigDecimal.ZERO, HUNDRED,
                "Phần trăm giảm giá phải từ 0% đến 100%");
        BigDecimal uplift = validateOptionalRange(req.expectedUpliftPct(), BigDecimal.ZERO, MAX_UPLIFT,
                "Mức tăng dự kiến phải từ 0% đến 500%");
        String appliesTo = (req.appliesTo() == null || req.appliesTo().isBlank())
                ? "ALL"
                : req.appliesTo().trim().toUpperCase(Locale.ROOT);
        if (!"ALL".equals(appliesTo) && !"SKU".equals(appliesTo)) {
            throw new BusinessException("Phạm vi áp dụng chỉ hỗ trợ ALL hoặc SKU", HttpStatus.BAD_REQUEST, "INVALID_EVENT_SCOPE");
        }
        List<Long> skuIds = Collections.emptyList();
        if ("SKU".equals(appliesTo)) {
            if (req.skuIds() == null || req.skuIds().isEmpty()) {
                throw new BusinessException("Vui lòng chọn ít nhất một SKU khi áp dụng theo SKU", HttpStatus.BAD_REQUEST, "SKU_IDS_REQUIRED");
            }
            Set<Long> unique = new LinkedHashSet<>(req.skuIds());
            Integer owned = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM product_skus WHERE tenant_id = :tenantId AND id IN (:ids)",
                    new MapSqlParameterSource().addValue("tenantId", tenantId).addValue("ids", unique),
                    Integer.class);
            if (owned == null || owned != unique.size()) {
                throw new BusinessException("Một hoặc nhiều SKU không thuộc cửa hàng hiện tại", HttpStatus.BAD_REQUEST, "INVALID_SKU_IDS");
            }
            skuIds = new ArrayList<>(unique);
        }
        String details = trimToNull(req.details(), 500);
        return new ValidatedShopEvent(name, platform, eventType, startDate, endDate, discount, uplift, appliesTo, skuIds, details);
    }

    private CalendarEventItem toPlatformItem(TemplateEvent tpl, DecisionRow dec, LocalDate today) {
        return toPlatformItem(tpl, dec, today, null);
    }

    private CalendarEventItem toPlatformItem(TemplateEvent tpl, DecisionRow dec, LocalDate today,
                                             UpliftPredictorContext predictorCtx) {
        BigDecimal manualOverride = dec != null ? dec.expectedUpliftPct() : null;
        UpliftPrediction pred = predictorCtx != null
                ? predictForEvent("platform", tpl.templateKey(), tpl.kind(), null, tpl.defaultUpliftPct(), predictorCtx)
                : null;
        BigDecimal effective = manualOverride != null
                ? manualOverride
                : (pred != null ? pred.predictedUpliftPct() : tpl.defaultUpliftPct());
        return new CalendarEventItem(
                "platform:" + tpl.templateKey(),
                null,
                tpl.templateKey(),
                "platform",
                tpl.name(),
                tpl.platform(),
                tpl.kind(),
                null,
                tpl.startDate(),
                tpl.endDate(),
                null,
                manualOverride,
                effective,
                pred,
                "ALL",
                List.of(),
                dec != null ? dec.notes() : null,
                dec != null ? dec.decision() : null,
                tpl.endDate().isBefore(today),
                !today.isBefore(tpl.startDate()) && !today.isAfter(tpl.endDate())
        );
    }

    private CalendarEventItem toShopItem(ShopEventRow r, List<Long> skuIds, LocalDate today,
                                         UpliftPredictorContext predictorCtx) {
        BigDecimal manualOverride = r.expectedUpliftPct();
        UpliftPrediction pred = predictorCtx != null
                ? predictForEvent("shop", null, "Sự kiện shop", r.eventType(), DEFAULT_SHOP_COLD_START_UPLIFT, predictorCtx)
                : null;
        BigDecimal effective = manualOverride != null
                ? manualOverride
                : (pred != null ? pred.predictedUpliftPct() : DEFAULT_SHOP_COLD_START_UPLIFT);
        return new CalendarEventItem(
                "shop:" + r.id(),
                r.id(),
                null,
                "shop",
                r.name(),
                r.platform(),
                "Sự kiện shop",
                r.eventType(),
                r.startDate(),
                r.endDate(),
                r.discountPercent(),
                manualOverride,
                effective,
                pred,
                r.appliesTo(),
                skuIds,
                r.notes(),
                "JOIN",
                r.endDate().isBefore(today),
                !today.isBefore(r.startDate()) && !today.isAfter(r.endDate())
        );
    }

    /**
     * Loads a single bounded daily-units aggregate over the past 365 days plus past shop events,
     * enabling 3-tier order-history uplift prediction across all events in a calendar view.
     */
    private UpliftPredictorContext buildUpliftPredictorContext(Long tenantId, LocalDate today) {
        LocalDate fromDate = today.minusDays(365);
        Instant from = fromDate.atStartOfDay(VN_ZONE).toInstant();
        Instant to = today.plusDays(1).atStartOfDay(VN_ZONE).toInstant();

        Map<LocalDate, Long> dailyUnits = new HashMap<>();
        String dailySql = """
                SELECT (COALESCE(o.marketplace_created_at, o.created_at) AT TIME ZONE 'Asia/Ho_Chi_Minh')::date AS vn_date,
                       COALESCE(SUM(COALESCE(oi.quantity, 0)), 0) AS unit_cnt
                FROM order_items oi
                JOIN orders o ON o.id = oi.order_id AND o.tenant_id = oi.tenant_id
                WHERE oi.tenant_id = :tenantId
                  AND LOWER(o.status::text) NOT IN ('cancelled', 'pending')
                  AND COALESCE(o.marketplace_created_at, o.created_at) >= :from
                  AND COALESCE(o.marketplace_created_at, o.created_at) < :to
                GROUP BY vn_date
                """;
        try {
            jdbc.query(dailySql,
                    new MapSqlParameterSource()
                            .addValue("tenantId", tenantId)
                            .addValue("from", Timestamp.from(from))
                            .addValue("to", Timestamp.from(to)),
                    rs -> {
                        Date dt = rs.getDate("vn_date");
                        if (dt != null) {
                            dailyUnits.put(dt.toLocalDate(), rs.getLong("unit_cnt"));
                        }
                    });
        } catch (Exception ignored) {
            // Keep empty map when order tables unavailable in minimal unit mocks
        }

        List<PastEventWindow> pastWindows = new ArrayList<>();
        Set<LocalDate> allEventDates = new HashSet<>();

        int currentYear = today.getYear();
        for (int yr : new int[]{currentYear - 1, currentYear}) {
            for (TemplateEvent tpl : catalog.platformEvents(yr)) {
                if (tpl.endDate().isBefore(fromDate) || !tpl.endDate().isBefore(today)) {
                    continue;
                }
                String bucket = classifyBucket("platform", tpl.templateKey(), tpl.kind(), null);
                pastWindows.add(new PastEventWindow(bucket, tpl.name(), tpl.startDate(), tpl.endDate()));
                markDates(allEventDates, tpl.startDate(), tpl.endDate());
            }
        }

        // Include past shop events from promotion_events
        try {
            String pastShopSql = """
                    SELECT name, event_type, start_date, end_date
                    FROM promotion_events
                    WHERE tenant_id = :tenantId
                      AND end_date >= :fromDate
                      AND end_date < :today
                    ORDER BY start_date DESC
                    """;
            jdbc.query(pastShopSql,
                    new MapSqlParameterSource()
                            .addValue("tenantId", tenantId)
                            .addValue("fromDate", Date.valueOf(fromDate))
                            .addValue("today", Date.valueOf(today)),
                    rs -> {
                        Date s = rs.getDate("start_date");
                        Date e = rs.getDate("end_date");
                        if (s != null && e != null) {
                            LocalDate start = s.toLocalDate();
                            LocalDate end = e.toLocalDate();
                            String bucket = classifyBucket("shop", null, "Sự kiện shop", rs.getString("event_type"));
                            pastWindows.add(new PastEventWindow(bucket, rs.getString("name"), start, end));
                            markDates(allEventDates, start, end);
                        }
                    });
        } catch (Exception ignored) {
            // Safe fallback for minimal mocks
        }

        // Compute recent clean baseline daily units (last 30d non-event days, up to 14 days)
        LocalDate earliestOrderDate = dailyUnits.keySet().stream().min(LocalDate::compareTo).orElse(null);
        int historySpanDays = earliestOrderDate != null
                ? (int) Math.max(1L, ChronoUnit.DAYS.between(earliestOrderDate, today) + 1)
                : 0;

        BigDecimal recentBaselineDailyUnits = computeCleanBaselineUnits(dailyUnits, allEventDates, today, earliestOrderDate);

        // Precompute Tier 1 weighted historical uplift per bucket
        Map<String, BucketHistoricalStats> historicalByBucket = new HashMap<>();
        Map<String, List<PastEventWindow>> groupedWindows = new HashMap<>();
        for (PastEventWindow w : pastWindows) {
            groupedWindows.computeIfAbsent(w.bucket(), k -> new ArrayList<>()).add(w);
        }

        for (Map.Entry<String, List<PastEventWindow>> entry : groupedWindows.entrySet()) {
            List<PastEventWindow> windows = entry.getValue();
            windows.sort(Comparator.comparing(PastEventWindow::endDate).reversed());

            double weightedSum = 0.0;
            double totalWeight = 0.0;
            int sampleCount = 0;
            List<String> sampleNames = new ArrayList<>();

            for (PastEventWindow w : windows) {
                if (earliestOrderDate == null || w.endDate().isBefore(earliestOrderDate)) {
                    continue;
                }
                long eventUnits = sumUnits(dailyUnits, w.startDate(), w.endDate());
                if (eventUnits <= 0) {
                    continue;
                }
                int eventDays = (int) ChronoUnit.DAYS.between(w.startDate(), w.endDate()) + 1;
                double eventDaily = eventUnits / (double) eventDays;
                BigDecimal baselineBd = computeCleanBaselineUnits(dailyUnits, allEventDates, w.startDate(), earliestOrderDate);
                double baselineDaily = baselineBd != null ? baselineBd.doubleValue() : 0.0;
                if (baselineDaily <= 0.0) {
                    continue;
                }
                double rawUplift = ((eventDaily - baselineDaily) / baselineDaily) * 100.0;
                double clamped = Math.max(0.0, Math.min(MAX_PREDICTED_UPLIFT.doubleValue(), rawUplift));
                long daysAgo = Math.max(1L, ChronoUnit.DAYS.between(w.endDate(), today));
                double weight = Math.max(0.4, 1.0 - (daysAgo / 400.0));
                weightedSum += clamped * weight;
                totalWeight += weight;
                sampleCount++;
                if (sampleNames.size() < 4 && !sampleNames.contains(w.name())) {
                    sampleNames.add(w.name());
                }
            }

            if (sampleCount > 0 && totalWeight > 0.0) {
                BigDecimal avg = BigDecimal.valueOf(weightedSum / totalWeight)
                        .setScale(1, RoundingMode.HALF_UP)
                        .max(BigDecimal.ZERO)
                        .min(MAX_PREDICTED_UPLIFT);
                historicalByBucket.put(entry.getKey(), new BucketHistoricalStats(avg, sampleCount, sampleNames));
            }
        }

        // Precompute Tier 2 store peak-day ratio (p90 vs median across active days in last 90d)
        BigDecimal storePeakRawUpliftPct = null;
        if (historySpanDays >= 30) {
            LocalDate p90Start = today.minusDays(90);
            List<Long> recentPositiveDays = dailyUnits.entrySet().stream()
                    .filter(e -> !e.getKey().isBefore(p90Start) && e.getKey().isBefore(today) && e.getValue() > 0)
                    .map(Map.Entry::getValue)
                    .sorted()
                    .toList();
            if (recentPositiveDays.size() >= 10) {
                double median = percentile(recentPositiveDays, 0.50);
                double p90 = percentile(recentPositiveDays, 0.90);
                if (median > 0.0) {
                    double ratioPct = Math.max(15.0, Math.min(150.0, ((p90 - median) / median) * 100.0));
                    storePeakRawUpliftPct = BigDecimal.valueOf(ratioPct).setScale(1, RoundingMode.HALF_UP);
                }
            }
        }

        return new UpliftPredictorContext(historySpanDays, recentBaselineDailyUnits, historicalByBucket, storePeakRawUpliftPct);
    }

    private UpliftPrediction predictForEvent(String source, String templateKey, String kind, String eventType,
                                             BigDecimal coldStartDefault, UpliftPredictorContext ctx) {
        String bucket = classifyBucket(source, templateKey, kind, eventType);
        BigDecimal baselineDaily = ctx.recentBaselineDailyUnits();

        // Tier 1: Same-type historical events from actual order history
        BucketHistoricalStats hist = ctx.historicalByBucket().get(bucket);
        if (hist != null && hist.sampleCount() > 0) {
            String confidence = hist.sampleCount() >= 2 ? "HIGH" : "MEDIUM";
            return new UpliftPrediction(
                    hist.weightedUpliftPct(),
                    confidence,
                    "HISTORICAL_SAME_TYPE",
                    hist.sampleCount(),
                    hist.sampleNames(),
                    baselineDaily,
                    estimateDailyUnits(baselineDaily, hist.weightedUpliftPct())
            );
        }

        // Tier 2: Store observed peak-day profile (>= 30 days history)
        if (ctx.storePeakRawUpliftPct() != null) {
            double tierScale = switch (bucket) {
                case "DOUBLE_DAY" -> 1.0;
                case "PAYDAY", "MID_MONTH", "FIRST_OF_MONTH" -> 0.60;
                default -> 0.75;
            };
            BigDecimal scaled = ctx.storePeakRawUpliftPct()
                    .multiply(BigDecimal.valueOf(tierScale))
                    .setScale(1, RoundingMode.HALF_UP)
                    .max(new BigDecimal("10.0"))
                    .min(new BigDecimal("150.0"));
            return new UpliftPrediction(
                    scaled,
                    "MEDIUM",
                    "STORE_PEAK_PROFILE",
                    0,
                    List.of(),
                    baselineDaily,
                    estimateDailyUnits(baselineDaily, scaled)
            );
        }

        // Tier 3: Cold-start benchmark prior
        BigDecimal prior = (coldStartDefault != null ? coldStartDefault : DEFAULT_SHOP_COLD_START_UPLIFT)
                .setScale(1, RoundingMode.HALF_UP);
        return new UpliftPrediction(
                prior,
                "LOW",
                "COLD_START_BENCHMARK",
                0,
                List.of(),
                baselineDaily,
                estimateDailyUnits(baselineDaily, prior)
        );
    }

    static String classifyBucket(String source, String templateKey, String kind, String eventType) {
        if ("shop".equalsIgnoreCase(source)) {
            return "SHOP:" + (eventType != null && !eventType.isBlank() ? eventType.trim() : "Khuyến mãi riêng");
        }
        String key = templateKey != null ? templateKey.toLowerCase(Locale.ROOT) : "";
        if (key.contains("-double-") || key.contains("-mid-year") || key.contains("-1212-") || "Chiến dịch lớn".equals(kind)) {
            return "DOUBLE_DAY";
        }
        if (key.contains("-payday-") || key.endsWith("-25")) {
            return "PAYDAY";
        }
        if (key.contains("-mid-") || key.endsWith("-15")) {
            return "MID_MONTH";
        }
        if (key.endsWith("-1")) {
            return "FIRST_OF_MONTH";
        }
        if ("Theo mùa".equals(kind)) {
            return "SEASONAL";
        }
        return "PLATFORM_OTHER";
    }

    private static BigDecimal computeCleanBaselineUnits(Map<LocalDate, Long> dailyUnits, Set<LocalDate> allEventDates,
                                                        LocalDate referenceStart, LocalDate earliestOrderDate) {
        if (earliestOrderDate == null || !referenceStart.isAfter(earliestOrderDate)) {
            return null;
        }
        LocalDate searchEnd = referenceStart.minusDays(1);
        LocalDate searchStart = referenceStart.minusDays(30);
        if (searchStart.isBefore(earliestOrderDate)) {
            searchStart = earliestOrderDate;
        }
        List<LocalDate> baselineDays = new ArrayList<>();
        LocalDate cursor = searchEnd;
        while (!cursor.isBefore(searchStart) && baselineDays.size() < 14) {
            if (!allEventDates.contains(cursor)) {
                baselineDays.add(cursor);
            }
            cursor = cursor.minusDays(1);
        }
        if (baselineDays.size() < 3) {
            baselineDays.clear();
            cursor = searchEnd;
            while (!cursor.isBefore(searchStart) && baselineDays.size() < 14) {
                baselineDays.add(cursor);
                cursor = cursor.minusDays(1);
            }
        }
        if (baselineDays.isEmpty()) {
            return null;
        }
        long sum = 0;
        for (LocalDate d : baselineDays) {
            sum += dailyUnits.getOrDefault(d, 0L);
        }
        if (sum <= 0) {
            return null;
        }
        return BigDecimal.valueOf(sum)
                .divide(BigDecimal.valueOf(baselineDays.size()), 1, RoundingMode.HALF_UP);
    }

    private static BigDecimal estimateDailyUnits(BigDecimal baselineDaily, BigDecimal upliftPct) {
        if (baselineDaily == null || upliftPct == null) {
            return null;
        }
        BigDecimal factor = BigDecimal.ONE.add(upliftPct.divide(HUNDRED, 4, RoundingMode.HALF_UP));
        return baselineDaily.multiply(factor).setScale(1, RoundingMode.HALF_UP);
    }

    private static long sumUnits(Map<LocalDate, Long> dailyUnits, LocalDate start, LocalDate end) {
        long sum = 0L;
        LocalDate c = start;
        while (!c.isAfter(end)) {
            sum += dailyUnits.getOrDefault(c, 0L);
            c = c.plusDays(1);
        }
        return sum;
    }

    private static void markDates(Set<LocalDate> set, LocalDate start, LocalDate end) {
        LocalDate c = start;
        while (!c.isAfter(end)) {
            set.add(c);
            c = c.plusDays(1);
        }
    }

    private static double percentile(List<Long> sorted, double q) {
        if (sorted.isEmpty()) return 0.0;
        double idx = q * (sorted.size() - 1);
        int lo = (int) Math.floor(idx);
        int hi = (int) Math.ceil(idx);
        if (lo == hi) return sorted.get(lo);
        double frac = idx - lo;
        return sorted.get(lo) * (1.0 - frac) + sorted.get(hi) * frac;
    }

    private static String normalizePlatform(String raw) {
        if (raw == null || raw.isBlank()) {
            return "BOTH";
        }
        String val = raw.trim().toUpperCase(Locale.ROOT);
        if ("SHOPEE".equals(val)) {
            return "SHOPEE";
        }
        if ("TIKTOK_SHOP".equals(val) || "TIKTOK SHOP".equals(val) || "TIKTOK".equals(val)) {
            return "TIKTOK_SHOP";
        }
        if ("BOTH".equals(val) || "CẢ HAI SÀN".equals(val)) {
            return "BOTH";
        }
        throw new BusinessException("Sàn áp dụng không hợp lệ: " + raw, HttpStatus.BAD_REQUEST, "INVALID_PLATFORM");
    }

    private static String platformSqlFilter(String platform) {
        if ("SHOPEE".equalsIgnoreCase(platform)) {
            return "shopee";
        }
        if ("TIKTOK_SHOP".equalsIgnoreCase(platform)) {
            return "tiktok_shop";
        }
        return "";
    }

    private static BigDecimal validateOptionalRange(BigDecimal val, BigDecimal min, BigDecimal max, String message) {
        if (val == null) {
            return null;
        }
        if (val.compareTo(min) < 0 || val.compareTo(max) > 0) {
            throw new BusinessException(message, HttpStatus.BAD_REQUEST, "INVALID_NUMERIC_RANGE");
        }
        return val;
    }

    private static String trimToNull(String val, int maxLen) {
        if (val == null) {
            return null;
        }
        String trimmed = val.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() > maxLen ? trimmed.substring(0, maxLen) : trimmed;
    }

    private LocalDate todayVn() {
        return clock.instant().atZone(VN_ZONE).toLocalDate();
    }

    private static BigDecimal nz(BigDecimal val) {
        return val == null ? BigDecimal.ZERO : val;
    }

    private static void requireTenant(Long tenantId) {
        if (tenantId == null || tenantId <= 0) {
            throw new BusinessException("tenantId is required", HttpStatus.BAD_REQUEST, "TENANT_REQUIRED");
        }
    }

    private record DecisionRow(String templateKey, String decision, BigDecimal expectedUpliftPct, String notes) {}

    private record ShopEventRow(
            Long id, String name, BigDecimal discountPercent, LocalDate startDate, LocalDate endDate,
            String appliesTo, String platform, String eventType, BigDecimal expectedUpliftPct, String notes
    ) {}

    private record ValidatedShopEvent(
            String name, String platform, String eventType, LocalDate startDate, LocalDate endDate,
            BigDecimal discountPercent, BigDecimal expectedUpliftPct, String appliesTo, List<Long> skuIds, String details
    ) {}

    private record DailyOrderStats(long orders, long units, BigDecimal revenue) {}

    private record PastEventWindow(String bucket, String name, LocalDate startDate, LocalDate endDate) {}

    private record BucketHistoricalStats(BigDecimal weightedUpliftPct, int sampleCount, List<String> sampleNames) {}

    private record UpliftPredictorContext(
            int historySpanDays,
            BigDecimal recentBaselineDailyUnits,
            Map<String, BucketHistoricalStats> historicalByBucket,
            BigDecimal storePeakRawUpliftPct
    ) {}
}
