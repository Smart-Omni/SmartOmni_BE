package com.smartomni.ai.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartomni.ai.dto.advisor.AdvisorSnapshotResponse;
import com.smartomni.ai.dto.advisor.AdvisorSnapshotResponse.AdvisorSummary;
import com.smartomni.ai.dto.advisor.AdvisorSnapshotResponse.SkuAdvisorRecommendation;
import com.smartomni.ai.dto.advisor.AdvisorSnapshotResponse.UpcomingEventSummary;
import com.smartomni.ai.dto.advisor.GenerateSnapshotRequest;
import com.smartomni.ai.dto.advisor.MarginGuardrailResponse;
import com.smartomni.ai.dto.advisor.MarginGuardrailResponse.ChannelMarginDetail;
import com.smartomni.ai.dto.advisor.MarginGuardrailResponse.MarginCheckRequest;
import com.smartomni.ai.dto.advisor.MarginGuardrailResponse.SkuMarginCheckItem;
import com.smartomni.ai.dto.advisor.PlanningConfigDto;
import com.smartomni.ai.dto.advisor.PlanningConfigsResponse;
import com.smartomni.ai.dto.advisor.UpsertPlanningConfigRequest;
import com.smartomni.ai.dto.advisor.WhatIfSimulationResponse;
import com.smartomni.ai.dto.advisor.WhatIfSimulationResponse.WhatIfSimulationRequest;
import com.smartomni.ai.dto.advisor.WhatIfSimulationResponse.WhatIfSkuOutcome;
import com.smartomni.ai.dto.calendar.CalendarMonthResponse.CalendarEventItem;
import com.smartomni.ai.entity.DemandForecast;
import com.smartomni.ai.service.DemandForecastService.ActiveForecastBundle;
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
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Deterministic multi-channel Inventory Advisor service.
 * Computes SKU sales velocity, shared inventory cover days, reorder points, MOQ-rounded reorder quantities,
 * and Sales Calendar uplift adjustments, persisting snapshots in {@code ai_advisor_snapshots}.
 */
@Service
public class InventoryAdvisorService {

    static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    static final Set<Integer> SUPPORTED_PERIODS = Set.of(7, 30, 60, 90, 180, 365, 730, 1095);
    static final int DEFAULT_LEAD_TIME_DAYS = 7;
    static final int DEFAULT_SAFETY_STOCK_DAYS = 3;
    static final int DEFAULT_MOQ = 1;
    private static final BigDecimal DEFAULT_MAJOR_UPLIFT = new BigDecimal("40.0");
    private static final BigDecimal DEFAULT_MINOR_UPLIFT = new BigDecimal("25.0");
    private static final BigDecimal MAX_BENCHMARK_UPLIFT = new BigDecimal("200.0");
    private static final BigDecimal DEFAULT_FEE_RATE_PCT = new BigDecimal("12.0");
    private static final BigDecimal HUNDRED = new BigDecimal("100");
    private static final BigDecimal LOW_MARGIN_THRESHOLD_PCT = new BigDecimal("10.0");

    private final NamedParameterJdbcTemplate jdbc;
    private final SalesCalendarService salesCalendarService;
    private final DemandForecastService demandForecastService;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Autowired
    public InventoryAdvisorService(NamedParameterJdbcTemplate jdbc,
                                   SalesCalendarService salesCalendarService,
                                   DemandForecastService demandForecastService,
                                   ObjectMapper objectMapper) {
        this(jdbc, salesCalendarService, demandForecastService, objectMapper, Clock.systemUTC());
    }

    InventoryAdvisorService(NamedParameterJdbcTemplate jdbc,
                            SalesCalendarService salesCalendarService,
                            ObjectMapper objectMapper,
                            Clock clock) {
        this(jdbc, salesCalendarService, null, objectMapper, clock);
    }

    InventoryAdvisorService(NamedParameterJdbcTemplate jdbc,
                            SalesCalendarService salesCalendarService,
                            DemandForecastService demandForecastService,
                            ObjectMapper objectMapper,
                            Clock clock) {
        this.jdbc = jdbc;
        this.salesCalendarService = salesCalendarService;
        this.demandForecastService = demandForecastService;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public AdvisorSnapshotResponse getLatestSnapshot(Long tenantId) {
        requireTenant(tenantId);
        String sql = """
                SELECT id, period_days, generated_at, available_history_days, insufficient_history,
                       include_calendar_uplift, summary_json::text AS summary_json,
                       sku_recommendations_json::text AS sku_recommendations_json
                FROM ai_advisor_snapshots
                WHERE tenant_id = :tenantId
                ORDER BY generated_at DESC, id DESC
                LIMIT 1
                """;
        List<AdvisorSnapshotResponse> rows = jdbc.query(sql,
                new MapSqlParameterSource("tenantId", tenantId),
                (rs, rowNum) -> {
                    Long id = rs.getLong("id");
                    int periodDays = rs.getInt("period_days");
                    Timestamp ts = rs.getTimestamp("generated_at");
                    Instant generatedAt = ts != null ? ts.toInstant() : clock.instant();
                    int availableHistoryDays = rs.getInt("available_history_days");
                    boolean insufficientHistory = rs.getBoolean("insufficient_history");
                    boolean includeCalendarUplift = rs.getBoolean("include_calendar_uplift");
                    PersistedSummaryPayload summaryPayload = parseSummaryPayload(rs.getString("summary_json"), periodDays);
                    List<SkuAdvisorRecommendation> products = parseProducts(rs.getString("sku_recommendations_json"));
                    return new AdvisorSnapshotResponse(
                            id,
                            periodDays,
                            summaryPayload.effectiveDays() > 0 ? summaryPayload.effectiveDays() : periodDays,
                            generatedAt,
                            availableHistoryDays,
                            insufficientHistory,
                            summaryPayload.partialHistory(),
                            summaryPayload.historyErrorCode(),
                            includeCalendarUplift,
                            summaryPayload.summary(),
                            summaryPayload.upcomingEvents() != null ? summaryPayload.upcomingEvents() : List.of(),
                            products
                    );
                });
        return rows.isEmpty() ? null : rows.get(0);
    }

    @Transactional
    public AdvisorSnapshotResponse generateSnapshot(Long tenantId, Long userId, GenerateSnapshotRequest req) {
        requireTenant(tenantId);
        int periodDays = (req != null && req.periodDays() != null) ? req.periodDays() : 7;
        if (!SUPPORTED_PERIODS.contains(periodDays)) {
            throw new BusinessException("Kỳ phân tích không được hỗ trợ: " + periodDays,
                    HttpStatus.BAD_REQUEST, "INVALID_PERIOD_DAYS");
        }
        boolean includeCalendarUplift = (req == null || req.includeCalendarUplift() == null) || req.includeCalendarUplift();

        LocalDate todayVn = todayVn();
        Instant now = clock.instant();
        int availableHistoryDays = loadAvailableHistoryDays(tenantId, todayVn);
        List<SkuStockRow> activeSkus = loadActiveSkuStocks(tenantId);

        boolean insufficientHistory = (availableHistoryDays == 0) || (periodDays > 30 && availableHistoryDays < periodDays);
        if (insufficientHistory) {
            AdvisorSummary emptySummary = new AdvisorSummary(
                    activeSkus.size(), 0, 0, 0L, BigDecimal.ZERO, 0L, 0L, 0
            );
            return new AdvisorSnapshotResponse(
                    null,
                    periodDays,
                    periodDays,
                    now,
                    availableHistoryDays,
                    true,
                    false,
                    "INSUFFICIENT_SALES_HISTORY",
                    includeCalendarUplift,
                    emptySummary,
                    List.of(),
                    List.of()
            );
        }

        boolean partialHistory = periodDays <= 30 && availableHistoryDays < periodDays;
        int effectiveDays = partialHistory ? availableHistoryDays : periodDays;

        // Current window: [todayVn - (effectiveDays - 1), todayVn] inclusive in VN timezone
        LocalDate currentStartDate = todayVn.minusDays(effectiveDays - 1L);
        Instant currentFrom = currentStartDate.atStartOfDay(VN_ZONE).toInstant();
        Instant currentTo = todayVn.plusDays(1).atStartOfDay(VN_ZONE).toInstant();
        Instant prevFrom = currentStartDate.minusDays(effectiveDays).atStartOfDay(VN_ZONE).toInstant();
        Instant prevTo = currentFrom;

        Map<Long, SkuSalesStats> salesBySku = loadCurrentWindowSales(tenantId, currentFrom, currentTo);
        Map<Long, Long> previousUnitsBySku = loadPreviousWindowUnits(tenantId, prevFrom, prevTo);
        UnmappedStats unmapped = loadUnmappedStats(tenantId, currentFrom, currentTo);

        PlanningConfigBundle configBundle = loadPlanningConfigBundle(tenantId);
        int maxLeadTime = Math.max(DEFAULT_LEAD_TIME_DAYS, configBundle.maxLeadTimeDays());
        int calendarHorizonDays = Math.max(30, maxLeadTime + 7);

        List<CalendarEventItem> rawUpcoming = salesCalendarService.loadActiveEventsInRange(
                tenantId, todayVn, todayVn.plusDays(calendarHorizonDays));

        boolean needsBenchmarks = rawUpcoming.stream().anyMatch(ev -> ev.expectedUpliftPct() == null && ev.prediction() == null);
        Map<String, BigDecimal> benchmarks = needsBenchmarks
                ? salesCalendarService.computeHistoricalUpliftBenchmarks(tenantId)
                : Map.of();

        List<ResolvedUpcomingEvent> resolvedUpcoming = new ArrayList<>(rawUpcoming.size());
        List<UpcomingEventSummary> upcomingSummaries = new ArrayList<>(rawUpcoming.size());
        for (CalendarEventItem ev : rawUpcoming) {
            ResolvedUplift ru = resolveEventUplift(ev, benchmarks);
            resolvedUpcoming.add(new ResolvedUpcomingEvent(ev, ru.upliftPct()));
            upcomingSummaries.add(new UpcomingEventSummary(
                    ev.eventKey(), ev.name(), ev.platform(), ev.startDate(), ev.endDate(),
                    ev.appliesTo(), ev.skuIds() != null ? ev.skuIds() : List.of(),
                    ru.upliftPct(), ru.source()
            ));
        }

        ActiveForecastBundle forecastBundle = loadActiveForecastBundleSafely(
                tenantId, todayVn.plusDays(1), Math.max(60, maxLeadTime));

        List<SkuAdvisorRecommendation> recommendations = new ArrayList<>(activeSkus.size());
        int warningCount = 0;
        int urgentCount = 0;
        int mlCoveredSkuCount = 0;
        long totalSuggestedUnits = 0L;
        BigDecimal estimatedReorderCost = BigDecimal.ZERO;

        for (SkuStockRow sku : activeSkus) {
            ResolvedPlanningConfig cfg = configBundle.resolveFor(sku.skuId());
            BigDecimal effectiveCostPrice = resolveSkuCostPrice(sku, configBundle);
            SkuSalesStats st = salesBySku.getOrDefault(sku.skuId(), SkuSalesStats.ZERO);
            long prevUnits = previousUnitsBySku.getOrDefault(sku.skuId(), 0L);

            double baselineVelocity = st.totalUnits() / (double) effectiveDays;
            List<DemandForecast> skuForecasts = forecastBundle.forecastsBySku()
                    .getOrDefault(sku.skuId(), List.of());

            Double mlLeadTimeDemand = resolveMlLeadTimeDemand(
                    forecastBundle, skuForecasts, todayVn.plusDays(1), cfg.leadTimeDays());

            double eventMultiplier;
            double effectiveVelocity;
            Double coverDays;
            int resolvedSafetyUnits;
            int reorderPoint;
            List<String> appliedEventNames;
            String forecastSource;
            String forecastModelVersion;

            if (mlLeadTimeDemand != null) {
                mlCoveredSkuCount++;
                forecastSource = "ML_ACTIVE";
                forecastModelVersion = forecastBundle.versionNumber();
                eventMultiplier = 1.0; // Recurring calendar/double-day effects are already learned by ML
                effectiveVelocity = cfg.leadTimeDays() > 0
                        ? mlLeadTimeDemand / (double) cfg.leadTimeDays()
                        : 0.0;
                resolvedSafetyUnits = cfg.safetyStockUnits() != null
                        ? cfg.safetyStockUnits()
                        : (int) Math.ceil(effectiveVelocity * cfg.safetyStockDays());
                coverDays = computeCumulativeCoverDays(sku.available(), skuForecasts, effectiveVelocity);
                reorderPoint = (int) Math.ceil(mlLeadTimeDemand + resolvedSafetyUnits);
                appliedEventNames = List.of();
            } else {
                forecastSource = resolveFallbackSource(forecastBundle);
                forecastModelVersion = null;
                UpliftCalculation upliftCalc = computeSkuEventMultiplier(
                        sku.skuId(), todayVn, cfg.leadTimeDays(), resolvedUpcoming);
                eventMultiplier = includeCalendarUplift ? upliftCalc.multiplier() : 1.0;
                effectiveVelocity = baselineVelocity * eventMultiplier;
                resolvedSafetyUnits = cfg.safetyStockUnits() != null
                        ? cfg.safetyStockUnits()
                        : (int) Math.ceil(effectiveVelocity * cfg.safetyStockDays());
                coverDays = effectiveVelocity > 0.0 ? round2(sku.available() / effectiveVelocity) : null;
                reorderPoint = (int) Math.ceil(effectiveVelocity * cfg.leadTimeDays() + resolvedSafetyUnits);
                appliedEventNames = includeCalendarUplift ? upliftCalc.eventNames() : List.of();
            }

            int shortage = Math.max(0, reorderPoint - sku.available());
            int suggestedReorderQty = shortage > 0
                    ? (int) (Math.ceil(shortage / (double) cfg.moq()) * cfg.moq())
                    : 0;
            Double daysPastLeadTime = coverDays != null ? round2(coverDays - cfg.leadTimeDays()) : null;
            Double trendPct = prevUnits > 0
                    ? round1((st.totalUnits() - prevUnits) * 100.0 / prevUnits)
                    : null;

            if (suggestedReorderQty > 0) {
                warningCount++;
                totalSuggestedUnits += suggestedReorderQty;
                if (effectiveCostPrice != null) {
                    estimatedReorderCost = estimatedReorderCost.add(
                            effectiveCostPrice.multiply(BigDecimal.valueOf(suggestedReorderQty)));
                }
            }
            if (daysPastLeadTime != null && daysPastLeadTime < 0) {
                urgentCount++;
            }

            recommendations.add(new SkuAdvisorRecommendation(
                    sku.skuId(),
                    sku.skuCode(),
                    sku.name(),
                    sku.basePrice(),
                    sku.available(),
                    sku.onHand(),
                    sku.reserved(),
                    st.totalUnits(),
                    prevUnits,
                    st.shopeeUnits(),
                    st.tiktokUnits(),
                    round2(baselineVelocity),
                    round4(eventMultiplier),
                    round2(effectiveVelocity),
                    coverDays,
                    cfg.leadTimeDays(),
                    cfg.safetyStockDays(),
                    cfg.safetyStockUnits(),
                    resolvedSafetyUnits,
                    cfg.moq(),
                    effectiveCostPrice,
                    cfg.configSource(),
                    reorderPoint,
                    shortage,
                    suggestedReorderQty,
                    daysPastLeadTime,
                    trendPct,
                    appliedEventNames,
                    forecastSource,
                    forecastModelVersion,
                    mlLeadTimeDemand != null ? (int) Math.ceil(mlLeadTimeDemand) : null
            ));
        }

        recommendations.sort(Comparator
                .comparing((SkuAdvisorRecommendation r) -> r.suggestedReorderQty() > 0 ? 0 : 1)
                .thenComparing(SkuAdvisorRecommendation::daysPastLeadTime, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(SkuAdvisorRecommendation::unitsSold, Comparator.reverseOrder())
                .thenComparing(SkuAdvisorRecommendation::skuCode));

        AdvisorSummary summary = new AdvisorSummary(
                activeSkus.size(),
                warningCount,
                urgentCount,
                totalSuggestedUnits,
                estimatedReorderCost.setScale(0, RoundingMode.HALF_UP),
                unmapped.lines(),
                unmapped.units(),
                upcomingSummaries.size(),
                mlCoveredSkuCount,
                (forecastBundle.hasActiveModel() && !forecastBundle.stale()) ? forecastBundle.versionNumber() : null
        );

        PersistedSummaryPayload summaryPayload = new PersistedSummaryPayload(
                effectiveDays, partialHistory, null, summary, upcomingSummaries);

        Long snapshotId = persistSnapshot(
                tenantId, userId, periodDays, now, availableHistoryDays, false, includeCalendarUplift,
                summaryPayload, recommendations);

        return new AdvisorSnapshotResponse(
                snapshotId,
                periodDays,
                effectiveDays,
                now,
                availableHistoryDays,
                false,
                partialHistory,
                null,
                includeCalendarUplift,
                summary,
                upcomingSummaries,
                recommendations
        );
    }

    @Transactional(readOnly = true)
    public PlanningConfigsResponse getPlanningConfigs(Long tenantId) {
        requireTenant(tenantId);
        String sql = """
                SELECT c.id, c.sku_id, ps.sku_code,
                       COALESCE(NULLIF(TRIM(CONCAT_WS(' · ', p.name, ps.variant_name)), ''), ps.sku_code) AS product_name,
                       c.lead_time_days, c.safety_stock_days, c.safety_stock_units, c.moq, c.cost_price, c.updated_at
                FROM ai_planning_configs c
                LEFT JOIN product_skus ps ON ps.id = c.sku_id AND ps.tenant_id = c.tenant_id
                LEFT JOIN products p ON p.id = ps.product_id AND p.tenant_id = c.tenant_id
                WHERE c.tenant_id = :tenantId
                ORDER BY c.sku_id NULLS FIRST, ps.sku_code ASC
                """;
        PlanningConfigDto[] tenantDefaultHolder = new PlanningConfigDto[1];
        List<PlanningConfigDto> overrides = new ArrayList<>();

        jdbc.query(sql, new MapSqlParameterSource("tenantId", tenantId), rs -> {
            long rawSkuId = rs.getLong("sku_id");
            Long skuId = rs.wasNull() ? null : rawSkuId;
            int safetyUnitsRaw = rs.getInt("safety_stock_units");
            Integer safetyUnits = rs.wasNull() ? null : safetyUnitsRaw;
            Timestamp updatedTs = rs.getTimestamp("updated_at");
            PlanningConfigDto dto = new PlanningConfigDto(
                    rs.getLong("id"),
                    skuId,
                    rs.getString("sku_code"),
                    rs.getString("product_name"),
                    rs.getInt("lead_time_days"),
                    rs.getInt("safety_stock_days"),
                    safetyUnits,
                    rs.getInt("moq"),
                    rs.getBigDecimal("cost_price"),
                    skuId == null ? "TENANT_DEFAULT" : "SKU",
                    updatedTs != null ? updatedTs.toInstant() : null
            );
            if (skuId == null) {
                tenantDefaultHolder[0] = dto;
            } else {
                overrides.add(dto);
            }
        });

        PlanningConfigDto tenantDefault = tenantDefaultHolder[0] != null
                ? tenantDefaultHolder[0]
                : new PlanningConfigDto(null, null, null, null,
                        DEFAULT_LEAD_TIME_DAYS, DEFAULT_SAFETY_STOCK_DAYS, null, DEFAULT_MOQ, null,
                        "SYSTEM_DEFAULT", null);
        return new PlanningConfigsResponse(tenantDefault, overrides);
    }

    @Transactional
    public PlanningConfigDto upsertDefaultPlanningConfig(Long tenantId, Long userId, UpsertPlanningConfigRequest req) {
        requireTenant(tenantId);
        ValidatedPlanningConfig cfg = validatePlanningConfig(req);
        String sql = """
                INSERT INTO ai_planning_configs (
                    tenant_id, sku_id, lead_time_days, safety_stock_days, safety_stock_units, moq, cost_price,
                    updated_by, created_at, updated_at
                ) VALUES (
                    :tenantId, NULL, :leadTimeDays, :safetyStockDays, :safetyStockUnits, :moq, :costPrice,
                    :userId, now(), now()
                )
                ON CONFLICT (tenant_id) WHERE sku_id IS NULL DO UPDATE SET
                    lead_time_days = EXCLUDED.lead_time_days,
                    safety_stock_days = EXCLUDED.safety_stock_days,
                    safety_stock_units = EXCLUDED.safety_stock_units,
                    moq = EXCLUDED.moq,
                    cost_price = EXCLUDED.cost_price,
                    updated_by = EXCLUDED.updated_by,
                    updated_at = now()
                """;
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("tenantId", tenantId)
                .addValue("leadTimeDays", cfg.leadTimeDays())
                .addValue("safetyStockDays", cfg.safetyStockDays())
                .addValue("safetyStockUnits", cfg.safetyStockUnits())
                .addValue("moq", cfg.moq())
                .addValue("costPrice", cfg.costPrice())
                .addValue("userId", userId);
        jdbc.update(sql, params);
        return getPlanningConfigs(tenantId).tenantDefault();
    }

    @Transactional
    public PlanningConfigDto upsertSkuPlanningConfig(Long tenantId, Long userId, Long skuId, UpsertPlanningConfigRequest req) {
        requireTenant(tenantId);
        if (skuId == null) {
            throw new BusinessException("Thiếu mã SKU", HttpStatus.BAD_REQUEST, "INVALID_SKU_ID");
        }
        Integer exists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM product_skus WHERE id = :skuId AND tenant_id = :tenantId",
                new MapSqlParameterSource().addValue("skuId", skuId).addValue("tenantId", tenantId),
                Integer.class);
        if (exists == null || exists == 0) {
            throw new ResourceNotFoundException("Không tìm thấy SKU #" + skuId);
        }

        ValidatedPlanningConfig cfg = validatePlanningConfig(req);
        String sql = """
                INSERT INTO ai_planning_configs (
                    tenant_id, sku_id, lead_time_days, safety_stock_days, safety_stock_units, moq, cost_price,
                    updated_by, created_at, updated_at
                ) VALUES (
                    :tenantId, :skuId, :leadTimeDays, :safetyStockDays, :safetyStockUnits, :moq, :costPrice,
                    :userId, now(), now()
                )
                ON CONFLICT (tenant_id, sku_id) WHERE sku_id IS NOT NULL DO UPDATE SET
                    lead_time_days = EXCLUDED.lead_time_days,
                    safety_stock_days = EXCLUDED.safety_stock_days,
                    safety_stock_units = EXCLUDED.safety_stock_units,
                    moq = EXCLUDED.moq,
                    cost_price = EXCLUDED.cost_price,
                    updated_by = EXCLUDED.updated_by,
                    updated_at = now()
                """;
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("tenantId", tenantId)
                .addValue("skuId", skuId)
                .addValue("leadTimeDays", cfg.leadTimeDays())
                .addValue("safetyStockDays", cfg.safetyStockDays())
                .addValue("safetyStockUnits", cfg.safetyStockUnits())
                .addValue("moq", cfg.moq())
                .addValue("costPrice", cfg.costPrice())
                .addValue("userId", userId);
        jdbc.update(sql, params);

        // Keep canonical product_skus.cost_price in sync when updated via planning config
        jdbc.update(
                "UPDATE product_skus SET cost_price = :costPrice, updated_at = now() WHERE id = :skuId AND tenant_id = :tenantId",
                new MapSqlParameterSource()
                        .addValue("costPrice", cfg.costPrice())
                        .addValue("skuId", skuId)
                        .addValue("tenantId", tenantId)
        );

        return getPlanningConfigs(tenantId).skuOverrides().stream()
                .filter(c -> skuId.equals(c.skuId()))
                .findFirst()
                .orElse(new PlanningConfigDto(null, skuId, null, null,
                        cfg.leadTimeDays(), cfg.safetyStockDays(), cfg.safetyStockUnits(), cfg.moq(), cfg.costPrice(),
                        "SKU", clock.instant()));
    }

    /**
     * Pre-sale margin guardrail: evaluates per-channel (Shopee & TikTok Shop) unit profit, net margin,
     * and break-even max safe discount (%) using universal SKU {@code cost_price},
     * synced {@code product_marketplace_links.platform_price}, and per-platform fee rates from {@code order_finance_snapshots}.
     */
    @Transactional(readOnly = true)
    public MarginGuardrailResponse checkPreSaleMargin(Long tenantId, MarginCheckRequest req) {
        requireTenant(tenantId);
        BigDecimal discountPct = (req != null && req.discountPercent() != null) ? req.discountPercent() : BigDecimal.ZERO;
        if (discountPct.compareTo(BigDecimal.ZERO) < 0 || discountPct.compareTo(HUNDRED) > 0) {
            throw new BusinessException("Phần trăm giảm giá phải từ 0% đến 100%", HttpStatus.BAD_REQUEST, "INVALID_DISCOUNT_PERCENT");
        }
        String platformScope = normalizePlatformScope(req != null ? req.platform() : null, "ALL");
        BigDecimal customFeeRate = req != null ? req.customFeeRatePct() : null;
        if (customFeeRate != null && (customFeeRate.compareTo(BigDecimal.ZERO) < 0 || customFeeRate.compareTo(new BigDecimal("50")) > 0)) {
            throw new BusinessException("Tỷ lệ phí sàn tùy chỉnh phải từ 0% đến 50%", HttpStatus.BAD_REQUEST, "INVALID_FEE_RATE");
        }

        PlatformFeeRates feeRates = computePlatformFeeRates(tenantId);
        FeeRateEstimate overallFee = customFeeRate != null
                ? new FeeRateEstimate(customFeeRate.setScale(1, RoundingMode.HALF_UP), "CUSTOM")
                : feeRates.overall();
        FeeRateEstimate shopeeFee = customFeeRate != null
                ? new FeeRateEstimate(customFeeRate.setScale(1, RoundingMode.HALF_UP), "CUSTOM")
                : feeRates.shopee();
        FeeRateEstimate tiktokFee = customFeeRate != null
                ? new FeeRateEstimate(customFeeRate.setScale(1, RoundingMode.HALF_UP), "CUSTOM")
                : feeRates.tiktok();

        PlanningConfigBundle configBundle = loadPlanningConfigBundle(tenantId);
        List<SkuStockRow> activeSkus = loadActiveSkuStocks(tenantId);
        if (req != null && req.skuId() != null) {
            activeSkus = activeSkus.stream().filter(s -> req.skuId().equals(s.skuId())).toList();
        }
        Map<Long, ChannelPrices> channelPricesBySku = loadChannelListingPrices(tenantId);

        List<SkuMarginCheckItem> items = new ArrayList<>();
        int lossRiskCount = 0;
        int lowMarginCount = 0;
        int safeCount = 0;
        int missingCostCount = 0;

        for (SkuStockRow sku : activeSkus) {
            ChannelPrices cp = channelPricesBySku.getOrDefault(sku.skuId(), ChannelPrices.EMPTY);

            // When filtering to a single marketplace, include ONLY SKUs actually listed on that marketplace
            if ("SHOPEE".equals(platformScope) && cp.shopeePrice() == null) {
                continue;
            }
            if ("TIKTOK_SHOP".equals(platformScope) && cp.tiktokPrice() == null) {
                continue;
            }

            BigDecimal costPrice = resolveSkuCostPrice(sku, configBundle);
            BigDecimal basePrice = sku.basePrice() != null ? sku.basePrice() : BigDecimal.ZERO;
            boolean hasAnyChannelPrice = cp.shopeePrice() != null || cp.tiktokPrice() != null;

            ChannelMarginDetail shopeeDetail = cp.shopeePrice() != null
                    ? evaluateChannelMargin("SHOPEE", cp.shopeePrice(), "MARKETPLACE_SYNCED", discountPct, shopeeFee, costPrice)
                    : notListedChannel("SHOPEE", shopeeFee);

            ChannelMarginDetail tiktokDetail = cp.tiktokPrice() != null
                    ? evaluateChannelMargin("TIKTOK_SHOP", cp.tiktokPrice(), "MARKETPLACE_SYNCED", discountPct, tiktokFee, costPrice)
                    : notListedChannel("TIKTOK_SHOP", tiktokFee);

            // Pick primary view / worst-case summary for sorting & backwards-compatible fields
            ChannelMarginDetail primary;
            if ("SHOPEE".equals(platformScope)) {
                primary = shopeeDetail;
            } else if ("TIKTOK_SHOP".equals(platformScope)) {
                primary = tiktokDetail;
            } else if (!hasAnyChannelPrice) {
                primary = evaluateChannelMargin("INTERNAL", basePrice, "INTERNAL_BASE_FALLBACK", discountPct, overallFee, costPrice);
            } else {
                primary = pickWorstChannel(shopeeDetail, tiktokDetail);
            }

            BigDecimal worstMaxSafeDiscount = computeConservativeMaxSafeDiscount(platformScope, shopeeDetail, tiktokDetail, primary);

            switch (primary.status()) {
                case "LOSS_RISK" -> lossRiskCount++;
                case "LOW_MARGIN" -> lowMarginCount++;
                case "SAFE" -> safeCount++;
                default -> missingCostCount++;
            }

            items.add(new SkuMarginCheckItem(
                    sku.skuId(),
                    sku.skuCode(),
                    sku.name(),
                    primary.listingPrice(),
                    primary.discountedPrice(),
                    primary.estimatedFeeAmount(),
                    costPrice,
                    primary.netProfitPerUnit(),
                    primary.netMarginPct(),
                    worstMaxSafeDiscount,
                    primary.status(),
                    shopeeDetail,
                    tiktokDetail
            ));
        }

        items.sort(Comparator.comparingInt((SkuMarginCheckItem i) -> statusRank(i.status()))
                .thenComparing(SkuMarginCheckItem::skuCode));

        FeeRateEstimate headlineFee = switch (platformScope) {
            case "SHOPEE" -> shopeeFee;
            case "TIKTOK_SHOP" -> tiktokFee;
            default -> overallFee;
        };

        return new MarginGuardrailResponse(
                platformScope,
                discountPct,
                headlineFee.feeRatePct(),
                headlineFee.source(),
                shopeeFee.feeRatePct(),
                shopeeFee.source(),
                tiktokFee.feeRatePct(),
                tiktokFee.source(),
                lossRiskCount,
                lowMarginCount,
                safeCount,
                missingCostCount,
                items
        );
    }

    @Transactional(readOnly = true)
    public FeeRateEstimate computeAveragePlatformFeeRate(Long tenantId) {
        return computePlatformFeeRates(tenantId).overall();
    }

    @Transactional(readOnly = true)
    public PlatformFeeRates computePlatformFeeRates(Long tenantId) {
        String sql = """
                SELECT LOWER(platform::text) AS platform,
                       COALESCE(SUM(COALESCE(merchandise_value, 0)), 0) AS total_merch,
                       COALESCE(SUM(COALESCE(platform_fees,
                           COALESCE(commission_fee, 0) + COALESCE(service_fee, 0)
                           + COALESCE(transaction_fee, 0) + COALESCE(tax_amount, 0))), 0) AS total_fees
                FROM order_finance_snapshots
                WHERE tenant_id = :tenantId
                  AND merchandise_value > 0
                GROUP BY LOWER(platform::text)
                """;
        try {
            List<PlatformFeeRow> rows = jdbc.query(sql, new MapSqlParameterSource("tenantId", tenantId), (rs, rowNum) -> {
                String platform = getOptionalString(rs, "platform");
                BigDecimal merch = rs.getBigDecimal("total_merch");
                BigDecimal fees = rs.getBigDecimal("total_fees");
                return new PlatformFeeRow(platform, merch, fees);
            });
            BigDecimal totalMerch = BigDecimal.ZERO;
            BigDecimal totalFees = BigDecimal.ZERO;
            BigDecimal shopeeMerch = BigDecimal.ZERO;
            BigDecimal shopeeFees = BigDecimal.ZERO;
            BigDecimal tiktokMerch = BigDecimal.ZERO;
            BigDecimal tiktokFees = BigDecimal.ZERO;

            for (PlatformFeeRow r : rows) {
                BigDecimal m = r.merch() != null ? r.merch() : BigDecimal.ZERO;
                BigDecimal f = r.fees() != null ? r.fees() : BigDecimal.ZERO;
                totalMerch = totalMerch.add(m);
                totalFees = totalFees.add(f);
                if ("shopee".equals(r.platform())) {
                    shopeeMerch = shopeeMerch.add(m);
                    shopeeFees = shopeeFees.add(f);
                } else if ("tiktok_shop".equals(r.platform()) || "tiktok".equals(r.platform())) {
                    tiktokMerch = tiktokMerch.add(m);
                    tiktokFees = tiktokFees.add(f);
                }
            }

            FeeRateEstimate overall = toFeeRateEstimate(totalMerch, totalFees);
            FeeRateEstimate shopee = shopeeMerch.compareTo(BigDecimal.ZERO) > 0 && shopeeFees.compareTo(BigDecimal.ZERO) > 0
                    ? toFeeRateEstimate(shopeeMerch, shopeeFees)
                    : overall;
            FeeRateEstimate tiktok = tiktokMerch.compareTo(BigDecimal.ZERO) > 0 && tiktokFees.compareTo(BigDecimal.ZERO) > 0
                    ? toFeeRateEstimate(tiktokMerch, tiktokFees)
                    : overall;
            return new PlatformFeeRates(overall, shopee, tiktok);
        } catch (Exception ex) {
            FeeRateEstimate def = new FeeRateEstimate(DEFAULT_FEE_RATE_PCT, "SYSTEM_DEFAULT");
            return new PlatformFeeRates(def, def, def);
        }
    }

    private static FeeRateEstimate toFeeRateEstimate(BigDecimal merch, BigDecimal fees) {
        if (merch != null && merch.compareTo(BigDecimal.ZERO) > 0 && fees != null && fees.compareTo(BigDecimal.ZERO) > 0) {
            BigDecimal pct = fees.multiply(HUNDRED).divide(merch, 1, RoundingMode.HALF_UP)
                    .max(BigDecimal.ZERO)
                    .min(new BigDecimal("50.0"));
            return new FeeRateEstimate(pct, "FINANCE_SNAPSHOTS");
        }
        return new FeeRateEstimate(DEFAULT_FEE_RATE_PCT, "SYSTEM_DEFAULT");
    }

    public record FeeRateEstimate(BigDecimal feeRatePct, String source) {}

    public record PlatformFeeRates(FeeRateEstimate overall, FeeRateEstimate shopee, FeeRateEstimate tiktok) {}

    public record ChannelPrices(BigDecimal shopeePrice, BigDecimal tiktokPrice) {
        static final ChannelPrices EMPTY = new ChannelPrices(null, null);
    }

    /**
     * Loads synced listing prices ({@code platform_price}) per SKU & channel strictly from CONNECTED
     * marketplace connections and active listings (matching {@code PublicStorefrontCatalogService}).
     */
    Map<Long, ChannelPrices> loadChannelListingPrices(Long tenantId) {
        String sql = """
                SELECT l.sku_id,
                       LOWER(l.platform::text) AS platform,
                       l.platform_price
                FROM product_marketplace_links l
                JOIN marketplace_connections c
                  ON c.id = l.connection_id AND c.tenant_id = l.tenant_id
                WHERE l.tenant_id = :tenantId
                  AND c.status::text = 'connected'
                  AND l.sku_id IS NOT NULL
                  AND l.platform_price IS NOT NULL
                  AND LOWER(l.platform::text) IN ('shopee', 'tiktok_shop')
                  AND UPPER(COALESCE(l.external_status, 'ACTIVE')) IN ('ACTIVATE', 'NORMAL', 'ACTIVE')
                ORDER BY l.last_synced_at DESC NULLS LAST, l.id DESC
                """;
        Map<Long, BigDecimal[]> acc = new HashMap<>();
        try {
            jdbc.query(sql, new MapSqlParameterSource("tenantId", tenantId), rs -> {
                long skuId = rs.getLong("sku_id");
                String platform = rs.getString("platform");
                BigDecimal price = rs.getBigDecimal("platform_price");
                if (price == null) return;
                BigDecimal[] pair = acc.computeIfAbsent(skuId, k -> new BigDecimal[2]);
                if ("shopee".equals(platform) && pair[0] == null) {
                    pair[0] = price;
                } else if (("tiktok_shop".equals(platform) || "tiktok".equals(platform)) && pair[1] == null) {
                    pair[1] = price;
                }
            });
        } catch (Exception ignored) {
            // Minimal mocks may not stub marketplace links
        }
        Map<Long, ChannelPrices> out = new HashMap<>(acc.size());
        acc.forEach((skuId, pair) -> out.put(skuId, new ChannelPrices(pair[0], pair[1])));
        return out;
    }

    /**
     * Interactive "What-If" campaign simulator: models hypothetical demand uplift (%), campaign duration,
     * platform scope, and discount (%) against current shared stock, MOQ reorder delta, and per-channel margin.
     */
    @Transactional(readOnly = true)
    public WhatIfSimulationResponse simulateWhatIf(Long tenantId, WhatIfSimulationRequest req) {
        requireTenant(tenantId);
        int periodDays = (req != null && req.periodDays() != null) ? req.periodDays() : 7;
        if (!SUPPORTED_PERIODS.contains(periodDays)) {
            throw new BusinessException("Kỳ phân tích không được hỗ trợ: " + periodDays,
                    HttpStatus.BAD_REQUEST, "INVALID_PERIOD_DAYS");
        }
        BigDecimal upliftPct = (req != null && req.upliftPct() != null) ? req.upliftPct() : new BigDecimal("50");
        if (upliftPct.compareTo(BigDecimal.ZERO) < 0 || upliftPct.compareTo(new BigDecimal("500")) > 0) {
            throw new BusinessException("Mức tăng nhu cầu giả định phải từ 0% đến 500%",
                    HttpStatus.BAD_REQUEST, "INVALID_UPLIFT_PCT");
        }
        int campaignDays = (req != null && req.campaignDays() != null) ? req.campaignDays() : 3;
        if (campaignDays < 1 || campaignDays > 30) {
            throw new BusinessException("Số ngày chiến dịch phải từ 1 đến 30 ngày",
                    HttpStatus.BAD_REQUEST, "INVALID_CAMPAIGN_DAYS");
        }
        BigDecimal discountPct = (req != null && req.discountPercent() != null) ? req.discountPercent() : BigDecimal.ZERO;
        if (discountPct.compareTo(BigDecimal.ZERO) < 0 || discountPct.compareTo(HUNDRED) > 0) {
            throw new BusinessException("Phần trăm giảm giá phải từ 0% đến 100%",
                    HttpStatus.BAD_REQUEST, "INVALID_DISCOUNT_PERCENT");
        }
        String platformScope = normalizePlatformScope(req != null ? req.platform() : null, "BOTH");

        LocalDate todayVn = todayVn();
        int availableHistoryDays = loadAvailableHistoryDays(tenantId, todayVn);
        int effectiveDays = (availableHistoryDays > 0 && periodDays <= 30 && availableHistoryDays < periodDays)
                ? availableHistoryDays
                : periodDays;

        LocalDate currentStartDate = todayVn.minusDays(effectiveDays - 1L);
        Instant currentFrom = currentStartDate.atStartOfDay(VN_ZONE).toInstant();
        Instant currentTo = todayVn.plusDays(1).atStartOfDay(VN_ZONE).toInstant();

        List<SkuStockRow> activeSkus = loadActiveSkuStocks(tenantId);
        if (req != null && req.skuId() != null) {
            activeSkus = activeSkus.stream().filter(s -> req.skuId().equals(s.skuId())).toList();
        }
        Map<Long, SkuSalesStats> salesBySku = loadCurrentWindowSales(tenantId, currentFrom, currentTo);
        PlanningConfigBundle configBundle = loadPlanningConfigBundle(tenantId);
        PlatformFeeRates feeRates = computePlatformFeeRates(tenantId);
        Map<Long, ChannelPrices> channelPricesBySku = loadChannelListingPrices(tenantId);

        double upliftFactor = 1.0 + upliftPct.doubleValue() / 100.0;

        List<WhatIfSkuOutcome> outcomes = new ArrayList<>();
        int stockoutRiskCount = 0;
        long totalExtraReorderUnits = 0L;
        BigDecimal estimatedExtraCapital = BigDecimal.ZERO;

        for (SkuStockRow sku : activeSkus) {
            ResolvedPlanningConfig cfg = configBundle.resolveFor(sku.skuId());
            BigDecimal costPrice = resolveSkuCostPrice(sku, configBundle);
            SkuSalesStats st = salesBySku.getOrDefault(sku.skuId(), SkuSalesStats.ZERO);
            ChannelPrices cp = channelPricesBySku.getOrDefault(sku.skuId(), ChannelPrices.EMPTY);
            BigDecimal basePrice = sku.basePrice() != null ? sku.basePrice() : BigDecimal.ZERO;

            // Baseline velocity: total shared demand (and channel-specific surge when a single platform runs a campaign)
            double totalBaselineVel = st.totalUnits() / (double) effectiveDays;
            double shopeeShare = computeChannelShare(st, cp, true);
            double tiktokShare = 1.0 - shopeeShare;

            double campaignVel;
            if ("SHOPEE".equals(platformScope)) {
                double shopeeBase = totalBaselineVel * shopeeShare;
                double otherBase = totalBaselineVel - shopeeBase;
                campaignVel = shopeeBase * upliftFactor + otherBase;
            } else if ("TIKTOK_SHOP".equals(platformScope)) {
                double tiktokBase = totalBaselineVel * tiktokShare;
                double otherBase = totalBaselineVel - tiktokBase;
                campaignVel = tiktokBase * upliftFactor + otherBase;
            } else {
                campaignVel = totalBaselineVel * upliftFactor;
            }

            int projectedCampaignUnits = (int) Math.ceil(campaignVel * campaignDays);
            boolean willStockoutDuringCampaign = projectedCampaignUnits > 0 && sku.available() < projectedCampaignUnits;

            // Simulate day-by-day depletion up to 90 days to find cover days & stockout date
            Double baselineCoverDays = totalBaselineVel > 0.0 ? round2(sku.available() / totalBaselineVel) : null;
            Double simulatedCoverDays = null;
            LocalDate stockoutDate = null;
            if (totalBaselineVel > 0.0) {
                double remaining = sku.available();
                double daysElapsed = 0.0;
                for (int day = 0; day < 90; day++) {
                    double dayDemand = day < campaignDays ? campaignVel : totalBaselineVel;
                    if (remaining <= dayDemand) {
                        daysElapsed += remaining / dayDemand;
                        stockoutDate = todayVn.plusDays(day);
                        remaining = 0.0;
                        break;
                    }
                    remaining -= dayDemand;
                    daysElapsed += 1.0;
                }
                if (remaining > 0.0) {
                    daysElapsed += remaining / totalBaselineVel;
                }
                simulatedCoverDays = round2(daysElapsed);
            }

            // Baseline vs campaign-adjusted reorder quantity over leadTimeDays + safety
            int baseSafety = cfg.safetyStockUnits() != null
                    ? cfg.safetyStockUnits()
                    : (int) Math.ceil(totalBaselineVel * cfg.safetyStockDays());
            int baseReorderPoint = (int) Math.ceil(totalBaselineVel * cfg.leadTimeDays() + baseSafety);
            int baseShortage = Math.max(0, baseReorderPoint - sku.available());
            int baseReorderQty = baseShortage > 0 ? (int) (Math.ceil(baseShortage / (double) cfg.moq()) * cfg.moq()) : 0;

            int campaignDaysInLead = Math.min(campaignDays, cfg.leadTimeDays());
            int normalDaysInLead = Math.max(0, cfg.leadTimeDays() - campaignDaysInLead);
            double leadDemandSim = campaignVel * campaignDaysInLead + totalBaselineVel * normalDaysInLead;
            double extraCampaignSurge = Math.max(0, campaignDays - campaignDaysInLead) * (campaignVel - totalBaselineVel);
            int simSafety = cfg.safetyStockUnits() != null
                    ? cfg.safetyStockUnits()
                    : (int) Math.ceil(Math.max(totalBaselineVel, campaignVel * ((double) campaignDays / Math.max(1, cfg.leadTimeDays() + cfg.safetyStockDays()))) * cfg.safetyStockDays());
            int simReorderPoint = (int) Math.ceil(leadDemandSim + extraCampaignSurge + simSafety);
            int simShortage = Math.max(0, simReorderPoint - sku.available());
            int simReorderQty = simShortage > 0 ? (int) (Math.ceil(simShortage / (double) cfg.moq()) * cfg.moq()) : 0;
            int extraReorder = Math.max(0, simReorderQty - baseReorderQty);

            // Per-channel campaign revenue & net profit
            BigDecimal shopeeUnitPrice = cp.shopeePrice() != null ? cp.shopeePrice() : basePrice;
            BigDecimal tiktokUnitPrice = cp.tiktokPrice() != null ? cp.tiktokPrice() : basePrice;

            ChannelMarginDetail shopeeUnit = evaluateChannelMargin("SHOPEE", shopeeUnitPrice,
                    cp.shopeePrice() != null ? "MARKETPLACE_SYNCED" : "INTERNAL_BASE_FALLBACK",
                    discountPct, feeRates.shopee(), costPrice);
            ChannelMarginDetail tiktokUnit = evaluateChannelMargin("TIKTOK_SHOP", tiktokUnitPrice,
                    cp.tiktokPrice() != null ? "MARKETPLACE_SYNCED" : "INTERNAL_BASE_FALLBACK",
                    discountPct, feeRates.tiktok(), costPrice);

            int shopeeUnitsProj;
            int tiktokUnitsProj;
            if ("SHOPEE".equals(platformScope)) {
                shopeeUnitsProj = projectedCampaignUnits;
                tiktokUnitsProj = 0;
            } else if ("TIKTOK_SHOP".equals(platformScope)) {
                shopeeUnitsProj = 0;
                tiktokUnitsProj = projectedCampaignUnits;
            } else {
                shopeeUnitsProj = (int) Math.round(projectedCampaignUnits * shopeeShare);
                tiktokUnitsProj = Math.max(0, projectedCampaignUnits - shopeeUnitsProj);
            }

            BigDecimal shopeeRev = shopeeUnitsProj > 0
                    ? shopeeUnit.discountedPrice().multiply(BigDecimal.valueOf(shopeeUnitsProj)).setScale(0, RoundingMode.HALF_UP)
                    : BigDecimal.ZERO;
            BigDecimal tiktokRev = tiktokUnitsProj > 0
                    ? tiktokUnit.discountedPrice().multiply(BigDecimal.valueOf(tiktokUnitsProj)).setScale(0, RoundingMode.HALF_UP)
                    : BigDecimal.ZERO;
            BigDecimal shopeeProfit = (shopeeUnitsProj > 0 && shopeeUnit.netProfitPerUnit() != null)
                    ? shopeeUnit.netProfitPerUnit().multiply(BigDecimal.valueOf(shopeeUnitsProj)).setScale(0, RoundingMode.HALF_UP)
                    : (shopeeUnitsProj == 0 ? BigDecimal.ZERO : null);
            BigDecimal tiktokProfit = (tiktokUnitsProj > 0 && tiktokUnit.netProfitPerUnit() != null)
                    ? tiktokUnit.netProfitPerUnit().multiply(BigDecimal.valueOf(tiktokUnitsProj)).setScale(0, RoundingMode.HALF_UP)
                    : (tiktokUnitsProj == 0 ? BigDecimal.ZERO : null);

            BigDecimal campaignRev = shopeeRev.add(tiktokRev);
            BigDecimal campaignProfit = null;
            if (costPrice != null) {
                BigDecimal sp = shopeeProfit != null ? shopeeProfit : BigDecimal.ZERO;
                BigDecimal tp = tiktokProfit != null ? tiktokProfit : BigDecimal.ZERO;
                campaignProfit = sp.add(tp);
            }

            String marginStatus;
            if ("SHOPEE".equals(platformScope)) {
                marginStatus = shopeeUnit.status();
            } else if ("TIKTOK_SHOP".equals(platformScope)) {
                marginStatus = tiktokUnit.status();
            } else {
                marginStatus = pickWorstChannel(shopeeUnit, tiktokUnit).status();
            }

            if (willStockoutDuringCampaign) {
                stockoutRiskCount++;
            }
            totalExtraReorderUnits += extraReorder;
            if (extraReorder > 0 && costPrice != null) {
                estimatedExtraCapital = estimatedExtraCapital.add(costPrice.multiply(BigDecimal.valueOf(extraReorder)));
            }

            outcomes.add(new WhatIfSkuOutcome(
                    sku.skuId(),
                    sku.skuCode(),
                    sku.name(),
                    sku.available(),
                    round2(totalBaselineVel),
                    round2(campaignVel),
                    projectedCampaignUnits,
                    baselineCoverDays,
                    simulatedCoverDays,
                    stockoutDate,
                    willStockoutDuringCampaign,
                    baseReorderQty,
                    simReorderQty,
                    extraReorder,
                    campaignRev,
                    campaignProfit,
                    marginStatus,
                    shopeeRev,
                    shopeeProfit,
                    cp.shopeePrice() != null || "SHOPEE".equals(platformScope) ? shopeeUnit.status() : "NOT_LISTED",
                    tiktokRev,
                    tiktokProfit,
                    cp.tiktokPrice() != null || "TIKTOK_SHOP".equals(platformScope) ? tiktokUnit.status() : "NOT_LISTED"
            ));
        }

        outcomes.sort(Comparator
                .comparing((WhatIfSkuOutcome o) -> o.willStockoutDuringCampaign() ? 0 : 1)
                .thenComparing(WhatIfSkuOutcome::extraReorderUnits, Comparator.reverseOrder())
                .thenComparing(WhatIfSkuOutcome::projectedCampaignUnits, Comparator.reverseOrder())
                .thenComparing(WhatIfSkuOutcome::skuCode));

        List<WhatIfSkuOutcome> topOutcomes = (req != null && req.skuId() != null)
                ? outcomes
                : outcomes.stream().limit(15).toList();

        return new WhatIfSimulationResponse(
                platformScope,
                periodDays,
                upliftPct,
                campaignDays,
                discountPct,
                feeRates.overall().feeRatePct(),
                feeRates.shopee().feeRatePct(),
                feeRates.tiktok().feeRatePct(),
                stockoutRiskCount,
                totalExtraReorderUnits,
                estimatedExtraCapital.setScale(0, RoundingMode.HALF_UP),
                topOutcomes
        );
    }

    static ChannelMarginDetail evaluateChannelMargin(String platform, BigDecimal listingPrice, String priceSource,
                                                     BigDecimal discountPct, FeeRateEstimate feeEstimate,
                                                     BigDecimal costPrice) {
        BigDecimal safePrice = listingPrice != null ? listingPrice : BigDecimal.ZERO;
        BigDecimal keepRatio = HUNDRED.subtract(discountPct).divide(HUNDRED, 4, RoundingMode.HALF_UP);
        BigDecimal feeRatio = feeEstimate.feeRatePct().divide(HUNDRED, 4, RoundingMode.HALF_UP);
        BigDecimal discountedPrice = safePrice.multiply(keepRatio).setScale(0, RoundingMode.HALF_UP);
        BigDecimal feeAmount = discountedPrice.multiply(feeRatio).setScale(0, RoundingMode.HALF_UP);

        if (costPrice == null) {
            return new ChannelMarginDetail(
                    platform, safePrice, priceSource, discountedPrice,
                    feeEstimate.feeRatePct(), feeEstimate.source(), feeAmount,
                    null, null, null, "MISSING_COST_PRICE"
            );
        }

        BigDecimal netProfit = discountedPrice.subtract(feeAmount).subtract(costPrice).setScale(0, RoundingMode.HALF_UP);
        BigDecimal netMarginPct = discountedPrice.compareTo(BigDecimal.ZERO) > 0
                ? netProfit.multiply(HUNDRED).divide(discountedPrice, 1, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;

        BigDecimal maxSafeDiscountPct = computeMaxSafeDiscountPct(safePrice, feeRatio, costPrice);

        String status;
        if (netProfit.compareTo(BigDecimal.ZERO) < 0) {
            status = "LOSS_RISK";
        } else if (netMarginPct.compareTo(LOW_MARGIN_THRESHOLD_PCT) < 0) {
            status = "LOW_MARGIN";
        } else {
            status = "SAFE";
        }

        return new ChannelMarginDetail(
                platform, safePrice, priceSource, discountedPrice,
                feeEstimate.feeRatePct(), feeEstimate.source(), feeAmount,
                netProfit, netMarginPct, maxSafeDiscountPct, status
        );
    }

    static BigDecimal computeMaxSafeDiscountPct(BigDecimal listingPrice, BigDecimal feeRatio, BigDecimal costPrice) {
        if (listingPrice == null || costPrice == null || listingPrice.compareTo(BigDecimal.ZERO) <= 0) {
            return BigDecimal.ZERO;
        }
        BigDecimal afterFeeUnit = listingPrice.multiply(BigDecimal.ONE.subtract(feeRatio));
        if (afterFeeUnit.compareTo(BigDecimal.ZERO) <= 0) {
            return BigDecimal.ZERO;
        }
        BigDecimal breakEvenRatio = costPrice.divide(afterFeeUnit, 4, RoundingMode.HALF_UP);
        BigDecimal maxDiscount = BigDecimal.ONE.subtract(breakEvenRatio).multiply(HUNDRED)
                .setScale(1, RoundingMode.HALF_UP);
        return maxDiscount.max(BigDecimal.ZERO).min(HUNDRED);
    }

    private static ChannelMarginDetail notListedChannel(String platform, FeeRateEstimate feeEstimate) {
        return new ChannelMarginDetail(
                platform, null, "NOT_LISTED", null,
                feeEstimate.feeRatePct(), feeEstimate.source(), null,
                null, null, null, "NOT_LISTED"
        );
    }

    private static ChannelMarginDetail pickWorstChannel(ChannelMarginDetail a, ChannelMarginDetail b) {
        if (a == null || "NOT_LISTED".equals(a.status())) return b;
        if (b == null || "NOT_LISTED".equals(b.status())) return a;
        return statusRank(a.status()) <= statusRank(b.status()) ? a : b;
    }

    private static BigDecimal computeConservativeMaxSafeDiscount(String scope, ChannelMarginDetail shopee,
                                                                 ChannelMarginDetail tiktok,
                                                                 ChannelMarginDetail primary) {
        if ("SHOPEE".equals(scope)) return shopee.maxSafeDiscountPct() != null ? shopee.maxSafeDiscountPct() : primary.maxSafeDiscountPct();
        if ("TIKTOK_SHOP".equals(scope)) return tiktok.maxSafeDiscountPct() != null ? tiktok.maxSafeDiscountPct() : primary.maxSafeDiscountPct();
        BigDecimal s = !"NOT_LISTED".equals(shopee.status()) ? shopee.maxSafeDiscountPct() : null;
        BigDecimal t = !"NOT_LISTED".equals(tiktok.status()) ? tiktok.maxSafeDiscountPct() : null;
        if (s != null && t != null) return s.min(t);
        if (s != null) return s;
        if (t != null) return t;
        return primary.maxSafeDiscountPct();
    }

    private static int statusRank(String status) {
        return switch (status != null ? status : "") {
            case "LOSS_RISK" -> 0;
            case "LOW_MARGIN" -> 1;
            case "SAFE" -> 2;
            case "MISSING_COST_PRICE" -> 3;
            default -> 4;
        };
    }

    private static double computeChannelShare(SkuSalesStats st, ChannelPrices cp, boolean forShopee) {
        long channelTotal = st.shopeeUnits() + st.tiktokUnits();
        if (channelTotal > 0) {
            return (forShopee ? st.shopeeUnits() : st.tiktokUnits()) / (double) channelTotal;
        }
        boolean hasShopee = cp.shopeePrice() != null;
        boolean hasTiktok = cp.tiktokPrice() != null;
        if (hasShopee && !hasTiktok) return forShopee ? 1.0 : 0.0;
        if (!hasShopee && hasTiktok) return forShopee ? 0.0 : 1.0;
        return 0.5;
    }

    private static String normalizePlatformScope(String raw, String defaultVal) {
        if (raw == null || raw.isBlank()) return defaultVal;
        String val = raw.trim().toUpperCase(java.util.Locale.ROOT);
        if ("SHOPEE".equals(val)) return "SHOPEE";
        if ("TIKTOK_SHOP".equals(val) || "TIKTOK".equals(val)) return "TIKTOK_SHOP";
        if ("BOTH".equals(val) || "ALL".equals(val)) return defaultVal;
        return defaultVal;
    }

    private static BigDecimal resolveSkuCostPrice(SkuStockRow sku, PlanningConfigBundle bundle) {
        if (sku.costPrice() != null) {
            return sku.costPrice();
        }
        ResolvedPlanningConfig skuOverride = bundle.skuMap().get(sku.skuId());
        return skuOverride != null ? skuOverride.costPrice() : null;
    }

    private static BigDecimal getOptionalBigDecimal(java.sql.ResultSet rs, String col) {
        try {
            return rs.getBigDecimal(col);
        } catch (Exception ex) {
            return null;
        }
    }

    private static String getOptionalString(java.sql.ResultSet rs, String col) {
        try {
            return rs.getString(col);
        } catch (Exception ex) {
            return null;
        }
    }

    private int loadAvailableHistoryDays(Long tenantId, LocalDate todayVn) {
        String sql = """
                SELECT MIN(COALESCE(marketplace_created_at, created_at)) AS earliest_order_at
                FROM orders
                WHERE tenant_id = :tenantId
                  AND LOWER(status::text) NOT IN ('cancelled', 'pending')
                """;
        Timestamp earliest = jdbc.queryForObject(sql, new MapSqlParameterSource("tenantId", tenantId), Timestamp.class);
        if (earliest == null) {
            return 0;
        }
        LocalDate earliestVn = earliest.toInstant().atZone(VN_ZONE).toLocalDate();
        long days = ChronoUnit.DAYS.between(earliestVn, todayVn) + 1;
        return (int) Math.max(1L, days);
    }

    private List<SkuStockRow> loadActiveSkuStocks(Long tenantId) {
        String sql = """
                SELECT ps.id, ps.sku_code,
                       COALESCE(NULLIF(TRIM(CONCAT_WS(' · ', p.name, ps.variant_name)), ''), ps.sku_code) AS display_name,
                       ps.base_price,
                       ps.cost_price,
                       GREATEST(0, COALESCE(inv.quantity_on_hand, 0) - COALESCE(inv.reserved_quantity, 0)) AS available,
                       COALESCE(inv.quantity_on_hand, 0) AS on_hand,
                       COALESCE(inv.reserved_quantity, 0) AS reserved
                FROM product_skus ps
                JOIN products p ON p.id = ps.product_id AND p.tenant_id = ps.tenant_id
                LEFT JOIN inventory inv ON inv.sku_id = ps.id AND inv.tenant_id = ps.tenant_id
                WHERE ps.tenant_id = :tenantId
                  AND LOWER(p.status::text) = 'active'
                ORDER BY ps.id ASC
                """;
        return jdbc.query(sql, new MapSqlParameterSource("tenantId", tenantId), (rs, rowNum) -> new SkuStockRow(
                rs.getLong("id"),
                rs.getString("sku_code"),
                rs.getString("display_name"),
                rs.getBigDecimal("base_price"),
                getOptionalBigDecimal(rs, "cost_price"),
                rs.getInt("available"),
                rs.getInt("on_hand"),
                rs.getInt("reserved")
        ));
    }

    private Map<Long, SkuSalesStats> loadCurrentWindowSales(Long tenantId, Instant from, Instant to) {
        String sql = """
                SELECT oi.sku_id,
                       LOWER(o.platform::text) AS platform,
                       COALESCE(SUM(COALESCE(oi.quantity, 0)), 0) AS units
                FROM order_items oi
                JOIN orders o ON o.id = oi.order_id AND o.tenant_id = oi.tenant_id
                WHERE oi.tenant_id = :tenantId
                  AND oi.sku_id IS NOT NULL
                  AND LOWER(o.status::text) NOT IN ('cancelled', 'pending')
                  AND COALESCE(o.marketplace_created_at, o.created_at) >= :from
                  AND COALESCE(o.marketplace_created_at, o.created_at) < :to
                GROUP BY oi.sku_id, LOWER(o.platform::text)
                """;
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("tenantId", tenantId)
                .addValue("from", Timestamp.from(from))
                .addValue("to", Timestamp.from(to));
        Map<Long, long[]> accum = new HashMap<>();
        jdbc.query(sql, params, rs -> {
            long skuId = rs.getLong("sku_id");
            String platform = rs.getString("platform");
            long units = rs.getLong("units");
            long[] arr = accum.computeIfAbsent(skuId, k -> new long[3]);
            arr[0] += units;
            if ("shopee".equals(platform)) {
                arr[1] += units;
            } else if ("tiktok".equals(platform) || "tiktok_shop".equals(platform)) {
                arr[2] += units;
            }
        });
        Map<Long, SkuSalesStats> out = new HashMap<>();
        accum.forEach((k, arr) -> out.put(k, new SkuSalesStats(arr[0], arr[1], arr[2])));
        return out;
    }

    private Map<Long, Long> loadPreviousWindowUnits(Long tenantId, Instant from, Instant to) {
        String sql = """
                SELECT oi.sku_id, COALESCE(SUM(COALESCE(oi.quantity, 0)), 0) AS units
                FROM order_items oi
                JOIN orders o ON o.id = oi.order_id AND o.tenant_id = oi.tenant_id
                WHERE oi.tenant_id = :tenantId
                  AND oi.sku_id IS NOT NULL
                  AND LOWER(o.status::text) NOT IN ('cancelled', 'pending')
                  AND COALESCE(o.marketplace_created_at, o.created_at) >= :from
                  AND COALESCE(o.marketplace_created_at, o.created_at) < :to
                GROUP BY oi.sku_id
                """;
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("tenantId", tenantId)
                .addValue("from", Timestamp.from(from))
                .addValue("to", Timestamp.from(to));
        Map<Long, Long> out = new HashMap<>();
        jdbc.query(sql, params, rs -> {
            out.put(rs.getLong("sku_id"), rs.getLong("units"));
        });
        return out;
    }

    private UnmappedStats loadUnmappedStats(Long tenantId, Instant from, Instant to) {
        String sql = """
                SELECT COUNT(*) AS unmapped_lines, COALESCE(SUM(COALESCE(oi.quantity, 0)), 0) AS unmapped_units
                FROM order_items oi
                JOIN orders o ON o.id = oi.order_id AND o.tenant_id = oi.tenant_id
                WHERE oi.tenant_id = :tenantId
                  AND oi.sku_id IS NULL
                  AND LOWER(o.status::text) NOT IN ('cancelled', 'pending')
                  AND COALESCE(o.marketplace_created_at, o.created_at) >= :from
                  AND COALESCE(o.marketplace_created_at, o.created_at) < :to
                """;
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("tenantId", tenantId)
                .addValue("from", Timestamp.from(from))
                .addValue("to", Timestamp.from(to));
        List<UnmappedStats> rows = jdbc.query(sql, params,
                (rs, rowNum) -> new UnmappedStats(rs.getLong("unmapped_lines"), rs.getLong("unmapped_units")));
        return rows.isEmpty() ? new UnmappedStats(0L, 0L) : rows.get(0);
    }

    private PlanningConfigBundle loadPlanningConfigBundle(Long tenantId) {
        String sql = """
                SELECT sku_id, lead_time_days, safety_stock_days, safety_stock_units, moq, cost_price
                FROM ai_planning_configs
                WHERE tenant_id = :tenantId
                """;
        ResolvedPlanningConfig[] tenantDefault = new ResolvedPlanningConfig[1];
        Map<Long, ResolvedPlanningConfig> skuMap = new HashMap<>();
        jdbc.query(sql, new MapSqlParameterSource("tenantId", tenantId), rs -> {
            long rawSkuId = rs.getLong("sku_id");
            Long skuId = rs.wasNull() ? null : rawSkuId;
            int safetyRaw = rs.getInt("safety_stock_units");
            Integer safetyUnits = rs.wasNull() ? null : safetyRaw;
            ResolvedPlanningConfig cfg = new ResolvedPlanningConfig(
                    rs.getInt("lead_time_days"),
                    rs.getInt("safety_stock_days"),
                    safetyUnits,
                    rs.getInt("moq"),
                    rs.getBigDecimal("cost_price"),
                    skuId == null ? "TENANT_DEFAULT" : "SKU"
            );
            if (skuId == null) {
                tenantDefault[0] = cfg;
            } else {
                skuMap.put(skuId, cfg);
            }
        });
        return new PlanningConfigBundle(tenantDefault[0], skuMap);
    }

    private Long persistSnapshot(Long tenantId, Long userId, int periodDays, Instant generatedAt,
                                 int availableHistoryDays, boolean insufficientHistory, boolean includeCalendarUplift,
                                 PersistedSummaryPayload summaryPayload, List<SkuAdvisorRecommendation> recommendations) {
        String summaryJson;
        String skuJson;
        try {
            summaryJson = objectMapper.writeValueAsString(summaryPayload);
            skuJson = objectMapper.writeValueAsString(recommendations);
        } catch (Exception ex) {
            throw new BusinessException("Không thể tuần tự hóa dữ liệu phân tích AI",
                    HttpStatus.INTERNAL_SERVER_ERROR, "SNAPSHOT_SERIALIZATION_ERROR");
        }

        String sql = """
                INSERT INTO ai_advisor_snapshots (
                    tenant_id, period_days, generated_at, available_history_days, insufficient_history,
                    include_calendar_uplift, summary_json, sku_recommendations_json, created_by, created_at, updated_at
                ) VALUES (
                    :tenantId, :periodDays, :generatedAt, :availableHistoryDays, :insufficientHistory,
                    :includeCalendarUplift, CAST(:summaryJson AS jsonb), CAST(:skuJson AS jsonb), :userId, now(), now()
                )
                """;
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("tenantId", tenantId)
                .addValue("periodDays", periodDays)
                .addValue("generatedAt", Timestamp.from(generatedAt))
                .addValue("availableHistoryDays", availableHistoryDays)
                .addValue("insufficientHistory", insufficientHistory)
                .addValue("includeCalendarUplift", includeCalendarUplift)
                .addValue("summaryJson", summaryJson)
                .addValue("skuJson", skuJson)
                .addValue("userId", userId);

        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(sql, params, keyHolder, new String[]{"id"});
        Number key = keyHolder.getKey();
        return key != null ? key.longValue() : null;
    }

    private ResolvedUplift resolveEventUplift(CalendarEventItem ev, Map<String, BigDecimal> benchmarks) {
        if (ev.expectedUpliftPct() != null) {
            return new ResolvedUplift(ev.expectedUpliftPct(), "MANUAL_OVERRIDE");
        }
        if (ev.prediction() != null && ev.prediction().predictedUpliftPct() != null) {
            BigDecimal clamped = ev.prediction().predictedUpliftPct()
                    .max(BigDecimal.ZERO)
                    .min(MAX_BENCHMARK_UPLIFT);
            return new ResolvedUplift(clamped, ev.prediction().source());
        }
        String bucket = "shop".equals(ev.source())
                ? "shop:" + (ev.eventType() != null ? ev.eventType() : "other")
                : "platform:" + (ev.kind() != null ? ev.kind() : "Lịch sàn");
        BigDecimal hist = benchmarks.get(bucket);
        if (hist != null) {
            BigDecimal clamped = hist.max(BigDecimal.ZERO).min(MAX_BENCHMARK_UPLIFT);
            return new ResolvedUplift(clamped, "HISTORICAL_BENCHMARK");
        }
        boolean isMajor = "Chiến dịch lớn".equals(ev.kind())
                || (ev.templateKey() != null && ev.templateKey().contains("-double-"));
        return new ResolvedUplift(isMajor ? DEFAULT_MAJOR_UPLIFT : DEFAULT_MINOR_UPLIFT, "CONSERVATIVE_DEFAULT");
    }

    private UpliftCalculation computeSkuEventMultiplier(Long skuId, LocalDate todayVn, int leadTimeDays,
                                                        List<ResolvedUpcomingEvent> upcoming) {
        if (upcoming.isEmpty()) {
            return new UpliftCalculation(1.0, List.of());
        }
        LocalDate horizonStart = todayVn;
        LocalDate horizonEnd = todayVn.plusDays(leadTimeDays + 7L);
        int horizonDays = leadTimeDays + 8;

        List<ResolvedUpcomingEvent> applicable = new ArrayList<>();
        Set<String> appliedNames = new LinkedHashSet<>();
        for (ResolvedUpcomingEvent rev : upcoming) {
            CalendarEventItem ev = rev.event();
            if (ev.endDate().isBefore(horizonStart) || ev.startDate().isAfter(horizonEnd)) {
                continue;
            }
            if ("SKU".equalsIgnoreCase(ev.appliesTo()) && (ev.skuIds() == null || !ev.skuIds().contains(skuId))) {
                continue;
            }
            applicable.add(rev);
            appliedNames.add(ev.name());
        }
        if (applicable.isEmpty()) {
            return new UpliftCalculation(1.0, List.of());
        }

        double totalDailyUpliftPct = 0.0;
        LocalDate d = horizonStart;
        while (!d.isAfter(horizonEnd)) {
            double maxDayUplift = 0.0;
            for (ResolvedUpcomingEvent rev : applicable) {
                CalendarEventItem ev = rev.event();
                if (!d.isBefore(ev.startDate()) && !d.isAfter(ev.endDate())) {
                    maxDayUplift = Math.max(maxDayUplift, rev.upliftPct().doubleValue());
                }
            }
            totalDailyUpliftPct += maxDayUplift;
            d = d.plusDays(1);
        }
        double avgUpliftPct = totalDailyUpliftPct / horizonDays;
        return new UpliftCalculation(1.0 + (avgUpliftPct / 100.0), new ArrayList<>(appliedNames));
    }

    private ValidatedPlanningConfig validatePlanningConfig(UpsertPlanningConfigRequest req) {
        if (req == null) {
            throw new BusinessException("Thiếu tham số kế hoạch nhập hàng", HttpStatus.BAD_REQUEST, "INVALID_PLANNING_CONFIG");
        }
        int leadTimeDays = req.leadTimeDays() != null ? req.leadTimeDays() : DEFAULT_LEAD_TIME_DAYS;
        if (leadTimeDays < 0 || leadTimeDays > 365) {
            throw new BusinessException("Thời gian nhập hàng phải từ 0 đến 365 ngày", HttpStatus.BAD_REQUEST, "INVALID_LEAD_TIME");
        }
        int safetyStockDays = req.safetyStockDays() != null ? req.safetyStockDays() : DEFAULT_SAFETY_STOCK_DAYS;
        if (safetyStockDays < 0 || safetyStockDays > 365) {
            throw new BusinessException("Số ngày tồn kho an toàn phải từ 0 đến 365 ngày", HttpStatus.BAD_REQUEST, "INVALID_SAFETY_DAYS");
        }
        Integer safetyStockUnits = req.safetyStockUnits();
        if (safetyStockUnits != null && safetyStockUnits < 0) {
            throw new BusinessException("Số lượng dự trữ an toàn không được âm", HttpStatus.BAD_REQUEST, "INVALID_SAFETY_UNITS");
        }
        int moq = req.moq() != null ? req.moq() : DEFAULT_MOQ;
        if (moq < 1 || moq > 100000) {
            throw new BusinessException("Lô nhập tối thiểu (MOQ) phải từ 1 đến 100.000", HttpStatus.BAD_REQUEST, "INVALID_MOQ");
        }
        BigDecimal costPrice = req.costPrice();
        if (costPrice != null && costPrice.compareTo(BigDecimal.ZERO) < 0) {
            throw new BusinessException("Giá vốn không được âm", HttpStatus.BAD_REQUEST, "INVALID_COST_PRICE");
        }
        return new ValidatedPlanningConfig(leadTimeDays, safetyStockDays, safetyStockUnits, moq, costPrice);
    }

    private PersistedSummaryPayload parseSummaryPayload(String json, int periodDays) {
        if (json == null || json.isBlank()) {
            return new PersistedSummaryPayload(periodDays, false, null,
                    new AdvisorSummary(0, 0, 0, 0L, BigDecimal.ZERO, 0L, 0L, 0), List.of());
        }
        try {
            return objectMapper.readValue(json, PersistedSummaryPayload.class);
        } catch (Exception ex) {
            return new PersistedSummaryPayload(periodDays, false, null,
                    new AdvisorSummary(0, 0, 0, 0L, BigDecimal.ZERO, 0L, 0L, 0), List.of());
        }
    }

    private List<SkuAdvisorRecommendation> parseProducts(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception ex) {
            return List.of();
        }
    }

    private LocalDate todayVn() {
        return clock.instant().atZone(VN_ZONE).toLocalDate();
    }

    private static void requireTenant(Long tenantId) {
        if (tenantId == null) {
            throw new BusinessException("Thiếu ngữ cảnh gian hàng (tenant)", HttpStatus.UNAUTHORIZED, "TENANT_REQUIRED");
        }
    }

    private static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private ActiveForecastBundle loadActiveForecastBundleSafely(Long tenantId, LocalDate fromDate, int horizonDays) {
        if (demandForecastService == null) {
            return ActiveForecastBundle.empty();
        }
        try {
            ActiveForecastBundle bundle = demandForecastService.loadActiveForecasts(tenantId, fromDate, horizonDays);
            return bundle != null ? bundle : ActiveForecastBundle.empty();
        } catch (Exception ex) {
            return ActiveForecastBundle.empty();
        }
    }

    private static Double resolveMlLeadTimeDemand(ActiveForecastBundle bundle,
                                                  List<DemandForecast> skuForecasts,
                                                  LocalDate startDate,
                                                  int leadTimeDays) {
        if (bundle == null || !bundle.hasActiveModel() || bundle.stale() || skuForecasts == null || skuForecasts.isEmpty()) {
            return null;
        }
        if (leadTimeDays <= 0) {
            return 0.0;
        }
        LocalDate endDate = startDate.plusDays(leadTimeDays - 1L);
        int matchedDays = 0;
        double sum = 0.0;
        for (DemandForecast df : skuForecasts) {
            LocalDate d = df.getForecastDate();
            if (d == null || d.isBefore(startDate) || d.isAfter(endDate)) {
                continue;
            }
            matchedDays++;
            double qty = df.getPredictedQuantity() != null ? df.getPredictedQuantity().doubleValue() : 0.0;
            sum += Math.max(0.0, qty);
        }
        return matchedDays >= leadTimeDays ? sum : null;
    }

    private static String resolveFallbackSource(ActiveForecastBundle bundle) {
        if (bundle == null || !bundle.hasActiveModel()) {
            return "FALLBACK_NO_ACTIVE_MODEL";
        }
        if (bundle.stale()) {
            return "FALLBACK_STALE_FORECAST";
        }
        return "FALLBACK_COLD_START_SKU";
    }

    private static Double computeCumulativeCoverDays(int available,
                                                     List<DemandForecast> skuForecasts,
                                                     double fallbackDailyVelocity) {
        if (available <= 0) {
            return (fallbackDailyVelocity > 0.0 || hasAnyPositiveDemand(skuForecasts)) ? 0.0 : null;
        }
        double remaining = available;
        double days = 0.0;
        double totalPredicted = 0.0;
        int count = 0;
        for (DemandForecast df : skuForecasts) {
            double dayQty = Math.max(0.0, df.getPredictedQuantity() != null ? df.getPredictedQuantity().doubleValue() : 0.0);
            totalPredicted += dayQty;
            count++;
            if (dayQty > 0.0 && remaining <= dayQty) {
                return round2(days + (remaining / dayQty));
            }
            remaining -= dayQty;
            days += 1.0;
        }
        double avgTailVelocity = count > 0 ? (totalPredicted / count) : fallbackDailyVelocity;
        double tailRate = avgTailVelocity > 0.0 ? avgTailVelocity : fallbackDailyVelocity;
        if (tailRate <= 0.0) {
            return null;
        }
        return round2(days + (remaining / tailRate));
    }

    private static boolean hasAnyPositiveDemand(List<DemandForecast> skuForecasts) {
        if (skuForecasts == null) return false;
        for (DemandForecast df : skuForecasts) {
            if (df.getPredictedQuantity() != null && df.getPredictedQuantity().compareTo(BigDecimal.ZERO) > 0) {
                return true;
            }
        }
        return false;
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }

    private record SkuStockRow(Long skuId, String skuCode, String name, BigDecimal basePrice, BigDecimal costPrice,
                               int available, int onHand, int reserved) {}

    private record PlatformFeeRow(String platform, BigDecimal merch, BigDecimal fees) {}

    private record SkuSalesStats(long totalUnits, long shopeeUnits, long tiktokUnits) {
        static final SkuSalesStats ZERO = new SkuSalesStats(0L, 0L, 0L);
    }

    private record UnmappedStats(long lines, long units) {}

    private record ResolvedPlanningConfig(int leadTimeDays, int safetyStockDays, Integer safetyStockUnits,
                                          int moq, BigDecimal costPrice, String configSource) {}

    private record PlanningConfigBundle(ResolvedPlanningConfig tenantDefault, Map<Long, ResolvedPlanningConfig> skuMap) {
        private static final ResolvedPlanningConfig SYSTEM_DEFAULT = new ResolvedPlanningConfig(
                DEFAULT_LEAD_TIME_DAYS, DEFAULT_SAFETY_STOCK_DAYS, null, DEFAULT_MOQ, null, "SYSTEM_DEFAULT");

        ResolvedPlanningConfig resolveFor(Long skuId) {
            ResolvedPlanningConfig sku = skuMap.get(skuId);
            if (sku != null) return sku;
            return tenantDefault != null ? tenantDefault : SYSTEM_DEFAULT;
        }

        int maxLeadTimeDays() {
            int max = tenantDefault != null ? tenantDefault.leadTimeDays() : DEFAULT_LEAD_TIME_DAYS;
            for (ResolvedPlanningConfig c : skuMap.values()) {
                if (c.leadTimeDays() > max) {
                    max = c.leadTimeDays();
                }
            }
            return max;
        }
    }

    private record ValidatedPlanningConfig(int leadTimeDays, int safetyStockDays, Integer safetyStockUnits,
                                           int moq, BigDecimal costPrice) {}

    private record ResolvedUplift(BigDecimal upliftPct, String source) {}

    private record ResolvedUpcomingEvent(CalendarEventItem event, BigDecimal upliftPct) {}

    private record UpliftCalculation(double multiplier, List<String> eventNames) {}

    record PersistedSummaryPayload(
            int effectiveDays,
            boolean partialHistory,
            String historyErrorCode,
            AdvisorSummary summary,
            List<UpcomingEventSummary> upcomingEvents
    ) {}
}
