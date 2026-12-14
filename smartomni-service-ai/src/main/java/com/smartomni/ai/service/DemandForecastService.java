package com.smartomni.ai.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartomni.ai.client.PythonAiServiceClient;
import com.smartomni.ai.dto.calendar.CalendarMonthResponse.CalendarEventItem;
import com.smartomni.ai.dto.forecast.ForecastRunResponse;
import com.smartomni.ai.dto.forecast.ForecastSummaryResponse;
import com.smartomni.ai.dto.forecast.ForecastSummaryResponse.LatestAttemptSummary;
import com.smartomni.ai.dto.forecast.ForecastTrainRequest;
import com.smartomni.ai.dto.forecast.ForecastTrainRequest.DailySaleRecord;
import com.smartomni.ai.dto.forecast.ForecastTrainRequest.SkuMetadata;
import com.smartomni.ai.dto.forecast.ForecastTrainResponse;
import com.smartomni.ai.dto.forecast.ForecastTrainResponse.BacktestPoint;
import com.smartomni.ai.dto.forecast.ForecastTrainResponse.FeatureImportanceItem;
import com.smartomni.ai.dto.forecast.ForecastTrainResponse.ForecastMetrics;
import com.smartomni.ai.dto.forecast.ForecastTrainResponse.SkuForecastPoint;
import com.smartomni.ai.entity.AiModelVersion;
import com.smartomni.ai.entity.DemandForecast;
import com.smartomni.ai.repository.AiModelVersionRepository;
import com.smartomni.ai.repository.DemandForecastRepository;
import com.smartomni.common.exception.BusinessException;
import com.smartomni.common.tenant.TenantContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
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
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * UC-14 / UC-35 / UC-37: Orchestrates demand forecasting training against {@code smartomni-ai-python},
 * evaluates RMSE against both the 7-day moving average baseline and the current ACTIVE model,
 * persists versioned forecasts, and serves read-only forecast queries without calling Python.
 */
@Slf4j
@Service
public class DemandForecastService {

    static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    static final int DEFAULT_HORIZON_DAYS = 60;
    static final int DEFAULT_BACKTEST_DAYS = 14;
    static final int MAX_HISTORY_DAYS = 1095;
    static final int MIN_TENANT_HISTORY_DAYS = 28;
    static final int MIN_TENANT_ORDER_COUNT = 30;
    static final int STALE_MODEL_THRESHOLD_DAYS = 14;
    static final BigDecimal BASELINE_TOLERANCE_MULTIPLIER = new BigDecimal("1.05");
    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private final PythonAiServiceClient pythonAiServiceClient;
    private final DemandForecastRepository demandForecastRepository;
    private final AiModelVersionRepository modelVersionRepository;
    private final NamedParameterJdbcTemplate jdbc;
    private final SalesCalendarService salesCalendarService;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Autowired
    public DemandForecastService(PythonAiServiceClient pythonAiServiceClient,
                                 DemandForecastRepository demandForecastRepository,
                                 AiModelVersionRepository modelVersionRepository,
                                 NamedParameterJdbcTemplate jdbc,
                                 SalesCalendarService salesCalendarService,
                                 ObjectMapper objectMapper) {
        this(pythonAiServiceClient, demandForecastRepository, modelVersionRepository,
                jdbc, salesCalendarService, objectMapper, Clock.systemUTC());
    }

    DemandForecastService(PythonAiServiceClient pythonAiServiceClient,
                          DemandForecastRepository demandForecastRepository,
                          AiModelVersionRepository modelVersionRepository,
                          NamedParameterJdbcTemplate jdbc,
                          SalesCalendarService salesCalendarService,
                          ObjectMapper objectMapper,
                          Clock clock) {
        this.pythonAiServiceClient = pythonAiServiceClient;
        this.demandForecastRepository = demandForecastRepository;
        this.modelVersionRepository = modelVersionRepository;
        this.jdbc = jdbc;
        this.salesCalendarService = salesCalendarService;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    /** Read-only snapshot passed to InventoryAdvisorService; never invokes Python. */
    public record ActiveForecastBundle(
            boolean hasActiveModel,
            boolean stale,
            Long modelVersionId,
            String versionNumber,
            Instant trainedAt,
            Map<Long, List<DemandForecast>> forecastsBySku
    ) {
        public static ActiveForecastBundle empty() {
            return new ActiveForecastBundle(false, false, null, null, null, Map.of());
        }
    }

    @Transactional
    public ForecastRunResponse runForecastForTenant(Long tenantId) {
        if (tenantId == null) {
            throw new BusinessException("Khong xac dinh duoc tenant.", HttpStatus.BAD_REQUEST, "TENANT_REQUIRED");
        }

        LocalDate todayVn = todayVn();
        LocalDate asOfDate = todayVn.minusDays(1);
        LocalDate historyStart = asOfDate.minusDays(MAX_HISTORY_DAYS - 1L);

        HistoryEligibility eligibility = loadTenantHistoryEligibility(tenantId, historyStart, todayVn);
        if (eligibility.historyDays() < MIN_TENANT_HISTORY_DAYS || eligibility.orderCount() < MIN_TENANT_ORDER_COUNT) {
            throw new BusinessException(
                    "Chua du lich su don hang de huan luyen mo hinh AI (can toi thieu "
                            + MIN_TENANT_HISTORY_DAYS + " ngay va " + MIN_TENANT_ORDER_COUNT
                            + " don hang; hien co " + eligibility.historyDays() + " ngay va "
                            + eligibility.orderCount() + " don).",
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INSUFFICIENT_HISTORY_FOR_ML");
        }

        List<SkuMetadata> skus = loadActiveSkusWithPlanning(tenantId);
        List<DailySaleRecord> dailySales = loadDailySales(tenantId, historyStart, todayVn);
        if (skus.isEmpty() || dailySales.isEmpty()) {
            throw new BusinessException(
                    "Khong co du lieu SKU hoac doanh so hop le de huan luyen mo hinh AI.",
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INSUFFICIENT_HISTORY_FOR_ML");
        }

        List<LocalDate> campaignDates = loadCampaignDates(tenantId, historyStart, todayVn.plusDays(DEFAULT_HORIZON_DAYS));

        ForecastTrainRequest request = new ForecastTrainRequest(
                tenantId,
                DEFAULT_HORIZON_DAYS,
                DEFAULT_BACKTEST_DAYS,
                asOfDate,
                campaignDates,
                skus,
                dailySales
        );

        ForecastTrainResponse trainResponse = pythonAiServiceClient.trainDemandForecast(request);
        ForecastMetrics metrics = trainResponse.metrics();
        if (metrics == null || trainResponse.forecasts() == null || trainResponse.forecasts().isEmpty()) {
            throw new BusinessException(
                    "Khong co SKU nao du toi thieu 14 ngay lich su de du bao bang mo hinh AI.",
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "INSUFFICIENT_HISTORY_FOR_ML");
        }

        AiModelVersion currentActive = modelVersionRepository
                .findByTenantIdAndModelTypeAndStatus(
                        tenantId, AiModelVersion.ModelType.DEMAND_FORECASTING, AiModelVersion.ModelStatus.ACTIVE)
                .orElse(null);

        Instant trainedAt = clock.instant();
        AiModelVersion newVersion = new AiModelVersion();
        newVersion.setTenantId(tenantId);
        newVersion.setModelType(AiModelVersion.ModelType.DEMAND_FORECASTING);
        newVersion.setVersionNumber(trainResponse.modelVersion());
        newVersion.setAlgorithm(trainResponse.algorithm() != null ? trainResponse.algorithm() : "HIST_GBDT_GLOBAL");
        newVersion.setRmse(metrics.rmse());
        newVersion.setMae(metrics.mae());
        newVersion.setWape(metrics.wape());
        newVersion.setBaselineRmse(metrics.baselineRmse());
        newVersion.setBaselineMae(metrics.baselineMae());
        newVersion.setBaselineWape(metrics.baselineWape());
        newVersion.setTrainingRows(metrics.trainingRows());
        newVersion.setSkuCount(metrics.skuCount());
        newVersion.setHistoryDays(metrics.historyDays());
        newVersion.setFeatureImportanceJson(toJsonNode(trainResponse.featureImportance()));
        newVersion.setBacktestSummaryJson(toJsonNode(trainResponse.backtestSeries()));
        newVersion.setTrainedAt(trainedAt);

        String rollbackReason = evaluateRollbackReason(metrics.rmse(), metrics.baselineRmse(), currentActive);
        boolean activated = (rollbackReason == null);

        if (activated) {
            newVersion.setStatus(AiModelVersion.ModelStatus.ACTIVE);
            newVersion.setRollbackReason(null);
            if (currentActive != null) {
                currentActive.setStatus(AiModelVersion.ModelStatus.ROLLED_BACK);
                currentActive.setRollbackReason("SUPERSEDED_BY_NEWER_MODEL");
                modelVersionRepository.save(currentActive);
            }
            log.info("Activated Demand Forecasting model version={} (RMSE={}, BaselineRMSE={}) for tenant={}",
                    newVersion.getVersionNumber(), metrics.rmse(), metrics.baselineRmse(), tenantId);
        } else {
            newVersion.setStatus(AiModelVersion.ModelStatus.ROLLED_BACK);
            newVersion.setRollbackReason(rollbackReason);
            log.info("Rolled back Demand Forecasting model version={} reason={} (RMSE={}, BaselineRMSE={}, ActiveRMSE={}) for tenant={}",
                    newVersion.getVersionNumber(), rollbackReason, metrics.rmse(), metrics.baselineRmse(),
                    currentActive != null ? currentActive.getRmse() : null, tenantId);
        }

        AiModelVersion savedVersion = modelVersionRepository.save(newVersion);

        int savedForecastCount = 0;
        if (activated) {
            List<DemandForecast> entities = new ArrayList<>(trainResponse.forecasts().size());
            for (SkuForecastPoint point : trainResponse.forecasts()) {
                DemandForecast forecast = new DemandForecast();
                forecast.setTenantId(tenantId);
                forecast.setSkuId(point.skuId());
                forecast.setModelVersionId(savedVersion.getId());
                forecast.setForecastDate(point.forecastDate());
                forecast.setPredictedQuantity(point.predictedQuantity());
                forecast.setRecommendedReorderQty(point.recommendedReorderQty());
                entities.add(forecast);
            }
            demandForecastRepository.saveAll(entities);
            savedForecastCount = entities.size();
        }

        int coldStartCount = trainResponse.coldStartSkuIds() != null ? trainResponse.coldStartSkuIds().size() : 0;
        return new ForecastRunResponse(
                tenantId,
                savedVersion.getId(),
                savedVersion.getVersionNumber(),
                savedVersion.getAlgorithm(),
                savedVersion.getStatus().name(),
                activated,
                rollbackReason,
                metrics.rmse(),
                metrics.mae(),
                metrics.wape(),
                metrics.baselineRmse(),
                metrics.baselineMae(),
                metrics.baselineWape(),
                computeImprovementPct(metrics.rmse(), metrics.baselineRmse()),
                metrics.trainingRows(),
                metrics.skuCount(),
                metrics.historyDays(),
                savedForecastCount,
                coldStartCount,
                trainedAt
        );
    }

    @Transactional(readOnly = true)
    public ForecastSummaryResponse getSummary(Long tenantId) {
        if (tenantId == null) {
            throw new BusinessException("Khong xac dinh duoc tenant.", HttpStatus.BAD_REQUEST, "TENANT_REQUIRED");
        }

        AiModelVersion active = modelVersionRepository
                .findByTenantIdAndModelTypeAndStatus(
                        tenantId, AiModelVersion.ModelType.DEMAND_FORECASTING, AiModelVersion.ModelStatus.ACTIVE)
                .orElse(null);

        AiModelVersion latest = modelVersionRepository
                .findFirstByTenantIdAndModelTypeOrderByTrainedAtDescIdDesc(
                        tenantId, AiModelVersion.ModelType.DEMAND_FORECASTING)
                .orElse(null);

        LatestAttemptSummary latestAttempt = latest == null ? null : new LatestAttemptSummary(
                latest.getId(),
                latest.getVersionNumber(),
                latest.getStatus() != null ? latest.getStatus().name() : null,
                latest.getRollbackReason(),
                latest.getRmse(),
                latest.getBaselineRmse(),
                latest.getTrainedAt()
        );

        if (active == null) {
            return new ForecastSummaryResponse(
                    false, false, STALE_MODEL_THRESHOLD_DAYS,
                    null, null, null, null, null,
                    null, null, null, null,
                    null, null, null, null,
                    null, null, null,
                    List.of(), List.of(), latestAttempt
            );
        }

        boolean stale = isModelStale(active.getTrainedAt());
        BigDecimal accuracyPct = computeAccuracyPct(active.getWape());
        BigDecimal improvementPct = computeImprovementPct(active.getRmse(), active.getBaselineRmse());

        return new ForecastSummaryResponse(
                true,
                stale,
                STALE_MODEL_THRESHOLD_DAYS,
                active.getId(),
                active.getVersionNumber(),
                active.getAlgorithm(),
                active.getStatus() != null ? active.getStatus().name() : null,
                active.getTrainedAt(),
                active.getRmse(),
                active.getMae(),
                active.getWape(),
                accuracyPct,
                active.getBaselineRmse(),
                active.getBaselineMae(),
                active.getBaselineWape(),
                improvementPct,
                active.getTrainingRows(),
                active.getSkuCount(),
                active.getHistoryDays(),
                parseFeatureImportance(active.getFeatureImportanceJson()),
                parseBacktestSeries(active.getBacktestSummaryJson()),
                latestAttempt
        );
    }

    /**
     * Read-only bulk lookup of ACTIVE model forecasts over [fromDate .. fromDate + horizonDays - 1].
     * Used by {@link InventoryAdvisorService}; never calls the Python service.
     */
    @Transactional(readOnly = true)
    public ActiveForecastBundle loadActiveForecasts(Long tenantId, LocalDate fromDate, int horizonDays) {
        if (tenantId == null || fromDate == null || horizonDays <= 0) {
            return ActiveForecastBundle.empty();
        }
        Optional<AiModelVersion> activeOpt = modelVersionRepository.findByTenantIdAndModelTypeAndStatus(
                tenantId, AiModelVersion.ModelType.DEMAND_FORECASTING, AiModelVersion.ModelStatus.ACTIVE);
        if (activeOpt.isEmpty()) {
            return ActiveForecastBundle.empty();
        }
        AiModelVersion active = activeOpt.get();
        boolean stale = isModelStale(active.getTrainedAt());
        if (stale) {
            return new ActiveForecastBundle(
                    true, true, active.getId(), active.getVersionNumber(), active.getTrainedAt(), Map.of());
        }

        LocalDate toDate = fromDate.plusDays(horizonDays - 1L);
        List<DemandForecast> rows = demandForecastRepository
                .findByTenantIdAndModelVersionIdAndForecastDateBetweenOrderBySkuIdAscForecastDateAsc(
                        tenantId, active.getId(), fromDate, toDate);

        Map<Long, List<DemandForecast>> bySku = new HashMap<>();
        for (DemandForecast row : rows) {
            bySku.computeIfAbsent(row.getSkuId(), k -> new ArrayList<>()).add(row);
        }

        return new ActiveForecastBundle(
                true, false, active.getId(), active.getVersionNumber(), active.getTrainedAt(), bySku);
    }

    @Transactional(readOnly = true)
    public List<DemandForecast> getForecastsForSku(Long tenantId, Long skuId) {
        return getForecastsForSku(tenantId, skuId, null, null);
    }

    @Transactional(readOnly = true)
    public List<DemandForecast> getForecastsForSku(Long tenantId, Long skuId, LocalDate fromDate, Integer days) {
        LocalDate effectiveFrom = fromDate != null ? fromDate : todayVn().plusDays(1);
        Optional<AiModelVersion> activeOpt = modelVersionRepository.findByTenantIdAndModelTypeAndStatus(
                tenantId, AiModelVersion.ModelType.DEMAND_FORECASTING, AiModelVersion.ModelStatus.ACTIVE);

        if (activeOpt.isPresent()) {
            Long versionId = activeOpt.get().getId();
            if (days != null && days > 0) {
                LocalDate toDate = effectiveFrom.plusDays(days - 1L);
                return demandForecastRepository
                        .findByTenantIdAndModelVersionIdAndSkuIdAndForecastDateBetweenOrderByForecastDateAsc(
                                tenantId, versionId, skuId, effectiveFrom, toDate);
            }
            return demandForecastRepository
                    .findByTenantIdAndModelVersionIdAndSkuIdAndForecastDateGreaterThanEqualOrderByForecastDateAsc(
                            tenantId, versionId, skuId, effectiveFrom);
        }

        if (days != null && days > 0) {
            LocalDate toDate = effectiveFrom.plusDays(days - 1L);
            return demandForecastRepository.findByTenantIdAndSkuIdAndForecastDateBetweenOrderByForecastDateAsc(
                    tenantId, skuId, effectiveFrom, toDate);
        }
        return demandForecastRepository.findByTenantIdAndSkuIdAndForecastDateGreaterThanEqualOrderByForecastDateAsc(
                tenantId, skuId, effectiveFrom);
    }

    /**
     * Sequentially retrains all active Pro tenants (one after another so the VPS never runs
     * concurrent ML training jobs). Isolates per-tenant failures.
     */
    public int retrainAllActiveTenants() {
        List<Long> tenantIds;
        try (var ignored = TenantContext.openScope(null, "SUPER_ADMIN", null)) {
            tenantIds = loadActiveProTenantIds();
        }

        int succeeded = 0;
        for (Long tenantId : tenantIds) {
            try (var ignored = TenantContext.openScope(tenantId, "TENANT_ADMIN", null)) {
                runForecastForTenant(tenantId);
                succeeded++;
            } catch (BusinessException ex) {
                log.info("Skipped forecast retrain for tenant={} ({}): {}", tenantId, ex.getErrorCode(), ex.getMessage());
            } catch (Exception ex) {
                log.warn("Forecast retrain failed for tenant={}: {}", tenantId, ex.getMessage());
            }
        }
        return succeeded;
    }

    static String evaluateRollbackReason(BigDecimal newRmse, BigDecimal baselineRmse, AiModelVersion currentActive) {
        if (newRmse == null) {
            return "MISSING_RMSE";
        }
        if (baselineRmse != null && baselineRmse.compareTo(BigDecimal.ZERO) > 0) {
            BigDecimal maxAllowed = baselineRmse.multiply(BASELINE_TOLERANCE_MULTIPLIER);
            if (newRmse.compareTo(maxAllowed) > 0) {
                return "WORSE_THAN_BASELINE";
            }
        }
        if (currentActive != null && currentActive.getRmse() != null
                && newRmse.compareTo(currentActive.getRmse()) > 0) {
            return "WORSE_THAN_ACTIVE";
        }
        return null;
    }

    boolean isModelStale(Instant trainedAt) {
        if (trainedAt == null) {
            return true;
        }
        long ageDays = ChronoUnit.DAYS.between(trainedAt, clock.instant());
        return ageDays > STALE_MODEL_THRESHOLD_DAYS;
    }

    static BigDecimal computeAccuracyPct(BigDecimal wape) {
        if (wape == null) {
            return null;
        }
        BigDecimal acc = HUNDRED.subtract(wape);
        if (acc.compareTo(BigDecimal.ZERO) < 0) {
            acc = BigDecimal.ZERO;
        }
        return acc.setScale(1, RoundingMode.HALF_UP);
    }

    static BigDecimal computeImprovementPct(BigDecimal rmse, BigDecimal baselineRmse) {
        if (rmse == null || baselineRmse == null || baselineRmse.compareTo(BigDecimal.ZERO) <= 0) {
            return null;
        }
        return baselineRmse.subtract(rmse)
                .multiply(HUNDRED)
                .divide(baselineRmse, 1, RoundingMode.HALF_UP);
    }

    private LocalDate todayVn() {
        return clock.instant().atZone(VN_ZONE).toLocalDate();
    }

    private record HistoryEligibility(int historyDays, long orderCount) {}

    private HistoryEligibility loadTenantHistoryEligibility(Long tenantId, LocalDate fromDate, LocalDate toExclusive) {
        String sql = """
                SELECT MIN(COALESCE(o.marketplace_created_at, o.created_at)) AS earliest_at,
                       COUNT(DISTINCT o.id) AS order_count
                FROM orders o
                WHERE o.tenant_id = :tenantId
                  AND LOWER(o.status::text) NOT IN ('cancelled', 'pending')
                  AND COALESCE(o.marketplace_created_at, o.created_at) >= :fromTs
                  AND COALESCE(o.marketplace_created_at, o.created_at) < :toTs
                """;
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("tenantId", tenantId)
                .addValue("fromTs", Timestamp.from(fromDate.atStartOfDay(VN_ZONE).toInstant()))
                .addValue("toTs", Timestamp.from(toExclusive.atStartOfDay(VN_ZONE).toInstant()));

        List<HistoryEligibility> rows = jdbc.query(sql, params, (rs, rowNum) -> {
            Timestamp earliest = rs.getTimestamp("earliest_at");
            long count = rs.getLong("order_count");
            if (earliest == null || count == 0L) {
                return new HistoryEligibility(0, 0L);
            }
            LocalDate earliestVn = earliest.toInstant().atZone(VN_ZONE).toLocalDate();
            int days = (int) Math.max(1L, ChronoUnit.DAYS.between(earliestVn, toExclusive.minusDays(1)) + 1);
            return new HistoryEligibility(days, count);
        });
        return rows.isEmpty() ? new HistoryEligibility(0, 0L) : rows.get(0);
    }

    private List<SkuMetadata> loadActiveSkusWithPlanning(Long tenantId) {
        String sql = """
                SELECT ps.id,
                       COALESCE(ps.base_price, 0) AS base_price,
                       GREATEST(0, COALESCE(inv.quantity_on_hand, 0) - COALESCE(inv.reserved_quantity, 0)) AS available_stock,
                       COALESCE(sc.lead_time_days, tc.lead_time_days, 7) AS lead_time_days,
                       COALESCE(sc.safety_stock_days, tc.safety_stock_days, 3) AS safety_stock_days,
                       COALESCE(sc.safety_stock_units, tc.safety_stock_units) AS safety_stock_units,
                       COALESCE(sc.moq, tc.moq, 1) AS moq
                FROM product_skus ps
                JOIN products p ON p.id = ps.product_id AND p.tenant_id = ps.tenant_id
                LEFT JOIN inventory inv ON inv.sku_id = ps.id AND inv.tenant_id = ps.tenant_id
                LEFT JOIN ai_planning_configs sc ON sc.tenant_id = ps.tenant_id AND sc.sku_id = ps.id
                LEFT JOIN ai_planning_configs tc ON tc.tenant_id = ps.tenant_id AND tc.sku_id IS NULL
                WHERE ps.tenant_id = :tenantId
                  AND LOWER(p.status::text) = 'active'
                ORDER BY ps.id ASC
                """;
        return jdbc.query(sql, new MapSqlParameterSource("tenantId", tenantId), (rs, rowNum) -> {
            int rawSafety = rs.getInt("safety_stock_units");
            Integer safetyUnits = rs.wasNull() ? null : rawSafety;
            return new SkuMetadata(
                    rs.getLong("id"),
                    rs.getBigDecimal("base_price").doubleValue(),
                    rs.getInt("available_stock"),
                    Math.max(1, rs.getInt("lead_time_days")),
                    Math.max(0, rs.getInt("safety_stock_days")),
                    safetyUnits,
                    Math.max(1, rs.getInt("moq"))
            );
        });
    }

    private List<DailySaleRecord> loadDailySales(Long tenantId, LocalDate fromDate, LocalDate toExclusive) {
        String sql = """
                SELECT oi.sku_id,
                       (COALESCE(o.marketplace_created_at, o.created_at) AT TIME ZONE 'Asia/Ho_Chi_Minh')::date AS sale_date,
                       COALESCE(SUM(COALESCE(oi.quantity, 0)), 0) AS qty
                FROM order_items oi
                JOIN orders o ON o.id = oi.order_id AND o.tenant_id = oi.tenant_id
                LEFT JOIN sales_outlier_exclusions ex
                       ON ex.tenant_id = oi.tenant_id AND ex.order_id = o.id AND ex.sku_id = oi.sku_id
                WHERE oi.tenant_id = :tenantId
                  AND oi.sku_id IS NOT NULL
                  AND ex.id IS NULL
                  AND LOWER(o.status::text) NOT IN ('cancelled', 'pending')
                  AND COALESCE(o.marketplace_created_at, o.created_at) >= :fromTs
                  AND COALESCE(o.marketplace_created_at, o.created_at) < :toTs
                GROUP BY oi.sku_id, (COALESCE(o.marketplace_created_at, o.created_at) AT TIME ZONE 'Asia/Ho_Chi_Minh')::date
                ORDER BY oi.sku_id ASC, sale_date ASC
                """;
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("tenantId", tenantId)
                .addValue("fromTs", Timestamp.from(fromDate.atStartOfDay(VN_ZONE).toInstant()))
                .addValue("toTs", Timestamp.from(toExclusive.atStartOfDay(VN_ZONE).toInstant()));

        return jdbc.query(sql, params, (rs, rowNum) -> {
            Date sqlDate = rs.getDate("sale_date");
            return new DailySaleRecord(
                    rs.getLong("sku_id"),
                    sqlDate.toLocalDate(),
                    Math.max(0, rs.getInt("qty"))
            );
        });
    }

    private List<LocalDate> loadCampaignDates(Long tenantId, LocalDate fromDate, LocalDate toDate) {
        if (salesCalendarService == null) {
            return List.of();
        }
        try {
            List<CalendarEventItem> events = salesCalendarService.loadActiveEventsInRange(tenantId, fromDate, toDate);
            if (events == null || events.isEmpty()) {
                return List.of();
            }
            Set<LocalDate> dates = new LinkedHashSet<>();
            for (CalendarEventItem ev : events) {
                if (ev.startDate() == null) {
                    continue;
                }
                LocalDate end = ev.endDate() != null ? ev.endDate() : ev.startDate();
                LocalDate cur = ev.startDate();
                int guard = 0;
                while (!cur.isAfter(end) && guard++ < 31) {
                    dates.add(cur);
                    cur = cur.plusDays(1);
                }
            }
            return new ArrayList<>(dates);
        } catch (Exception ex) {
            log.debug("Could not load sales calendar events for tenant={}: {}", tenantId, ex.getMessage());
            return List.of();
        }
    }

    private List<Long> loadActiveProTenantIds() {
        String sql = """
                SELECT DISTINCT t.id
                FROM tenants t
                JOIN subscription_plans sp ON sp.id = t.plan_id
                WHERE LOWER(t.status::text) = 'active'
                  AND UPPER(COALESCE(sp.name, '')) LIKE '%PRO%'
                ORDER BY t.id ASC
                """;
        return jdbc.query(sql, Collections.emptyMap(), (rs, rowNum) -> rs.getLong("id"));
    }

    private JsonNode toJsonNode(Object value) {
        if (value == null || objectMapper == null) {
            return null;
        }
        return objectMapper.valueToTree(value);
    }

    private List<FeatureImportanceItem> parseFeatureImportance(JsonNode node) {
        if (node == null || node.isNull() || objectMapper == null) {
            return List.of();
        }
        try {
            return objectMapper.convertValue(node, new TypeReference<>() {});
        } catch (Exception ex) {
            return List.of();
        }
    }

    private List<BacktestPoint> parseBacktestSeries(JsonNode node) {
        if (node == null || node.isNull() || objectMapper == null) {
            return List.of();
        }
        try {
            return objectMapper.convertValue(node, new TypeReference<>() {});
        } catch (Exception ex) {
            return List.of();
        }
    }
}
