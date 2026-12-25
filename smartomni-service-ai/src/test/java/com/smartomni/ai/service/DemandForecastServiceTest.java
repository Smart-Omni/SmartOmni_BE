package com.smartomni.ai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.smartomni.ai.client.PythonAiServiceClient;
import com.smartomni.ai.dto.forecast.ForecastRunResponse;
import com.smartomni.ai.dto.forecast.ForecastSummaryResponse;
import com.smartomni.ai.dto.forecast.ForecastTrainRequest;
import com.smartomni.ai.dto.forecast.ForecastTrainResponse;
import com.smartomni.ai.dto.forecast.ForecastTrainResponse.BacktestPoint;
import com.smartomni.ai.dto.forecast.ForecastTrainResponse.FeatureImportanceItem;
import com.smartomni.ai.dto.forecast.ForecastTrainResponse.ForecastMetrics;
import com.smartomni.ai.dto.forecast.ForecastTrainResponse.SkuForecastPoint;
import com.smartomni.ai.entity.AiModelVersion;
import com.smartomni.ai.repository.AiModelVersionRepository;
import com.smartomni.ai.repository.DemandForecastRepository;
import com.smartomni.common.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@DisplayName("DemandForecastService Unit Tests")
class DemandForecastServiceTest {

    private static final Instant FIXED_NOW = Instant.parse("2026-12-15T03:00:00Z");

    private PythonAiServiceClient pythonClient;
    private DemandForecastRepository forecastRepo;
    private AiModelVersionRepository versionRepo;
    private NamedParameterJdbcTemplate jdbc;
    private SalesCalendarService calendarService;
    private ObjectMapper objectMapper;
    private DemandForecastService service;

    @BeforeEach
    void setUp() {
        pythonClient = mock(PythonAiServiceClient.class);
        forecastRepo = mock(DemandForecastRepository.class);
        versionRepo = mock(AiModelVersionRepository.class);
        jdbc = mock(NamedParameterJdbcTemplate.class);
        calendarService = mock(SalesCalendarService.class);
        objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
        Clock fixedClock = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);

        service = new DemandForecastService(
                pythonClient, forecastRepo, versionRepo, jdbc, calendarService, objectMapper, fixedClock);

        when(calendarService.loadActiveEventsInRange(anyLong(), any(), any())).thenReturn(List.of());
        when(versionRepo.save(any(AiModelVersion.class))).thenAnswer(inv -> {
            AiModelVersion v = inv.getArgument(0);
            if (v.getId() == null) {
                v.setId(99L);
            }
            return v;
        });
    }

    @SuppressWarnings("unchecked")
    private void stubEligibleTenantQueries(int historyDays, long orderCount) {
        when(jdbc.query(contains("COUNT(DISTINCT o.id)"), any(SqlParameterSource.class), any(RowMapper.class)))
                .thenAnswer(inv -> {
                    // Use real RowMapper? Simpler: stub via ResultSet mock
                    var rs = mock(java.sql.ResultSet.class);
                    LocalDate earliest = LocalDate.of(2026, 12, 14).minusDays(Math.max(0, historyDays - 1));
                    when(rs.getTimestamp("earliest_at"))
                            .thenReturn(historyDays > 0 ? java.sql.Timestamp.from(earliest.atStartOfDay(DemandForecastService.VN_ZONE).toInstant()) : null);
                    when(rs.getLong("order_count")).thenReturn(orderCount);
                    RowMapper<?> mapper = inv.getArgument(2);
                    return List.of(mapper.mapRow(rs, 0));
                });

        when(jdbc.query(contains("FROM product_skus ps"), any(SqlParameterSource.class), any(RowMapper.class)))
                .thenReturn(List.of(new ForecastTrainRequest.SkuMetadata(101L, 250000.0, 20, 7, 3, null, 5)));

        when(jdbc.query(contains("FROM order_items oi"), any(SqlParameterSource.class), any(RowMapper.class)))
                .thenReturn(List.of(new ForecastTrainRequest.DailySaleRecord(101L, LocalDate.of(2026, 12, 1), 4)));
    }

    private ForecastTrainResponse sampleTrainResponse(String version, String rmse, String baselineRmse) {
        return new ForecastTrainResponse(
                version,
                "HIST_GBDT_GLOBAL",
                new ForecastMetrics(
                        new BigDecimal(rmse),
                        new BigDecimal("0.9500"),
                        new BigDecimal("18.5000"),
                        new BigDecimal(baselineRmse),
                        new BigDecimal("1.5000"),
                        new BigDecimal("29.0000"),
                        900,
                        12,
                        90
                ),
                List.of(new FeatureImportanceItem("rolling_mean_7", new BigDecimal("0.4200"))),
                List.of(new BacktestPoint(LocalDate.of(2026, 12, 1), new BigDecimal("40"), new BigDecimal("38"), new BigDecimal("30"))),
                List.of(202L),
                List.of(
                        new SkuForecastPoint(101L, LocalDate.of(2026, 12, 16), new BigDecimal("5.0000"), 15),
                        new SkuForecastPoint(101L, LocalDate.of(2026, 12, 17), new BigDecimal("6.2500"), 15)
                )
        );
    }

    @Test
    void activatesFirstValidModelAndPersistsForecasts() {
        stubEligibleTenantQueries(90, 200);
        when(versionRepo.findByTenantIdAndModelTypeAndStatus(1L, AiModelVersion.ModelType.DEMAND_FORECASTING, AiModelVersion.ModelStatus.ACTIVE))
                .thenReturn(Optional.empty());
        when(pythonClient.trainDemandForecast(any())).thenReturn(sampleTrainResponse("hgb-v1", "1.4200", "2.1500"));

        ForecastRunResponse res = service.runForecastForTenant(1L);

        assertTrue(res.activated());
        assertEquals("ACTIVE", res.status());
        assertNull(res.rollbackReason());
        assertEquals(2, res.forecastRowCount());
        assertEquals(1, res.coldStartSkuCount());
        assertEquals(new BigDecimal("34.0"), res.rmseImprovementPct());
        verify(forecastRepo).saveAll(argThat(list -> ((List<?>) list).size() == 2));
    }

    @Test
    void promotesNewModelWhenRmseImprovesOverActive() {
        stubEligibleTenantQueries(90, 200);
        AiModelVersion existing = new AiModelVersion();
        existing.setId(10L);
        existing.setTenantId(1L);
        existing.setRmse(new BigDecimal("1.8000"));
        existing.setStatus(AiModelVersion.ModelStatus.ACTIVE);

        when(versionRepo.findByTenantIdAndModelTypeAndStatus(1L, AiModelVersion.ModelType.DEMAND_FORECASTING, AiModelVersion.ModelStatus.ACTIVE))
                .thenReturn(Optional.of(existing));
        when(pythonClient.trainDemandForecast(any())).thenReturn(sampleTrainResponse("hgb-v2", "1.3000", "2.1000"));

        ForecastRunResponse res = service.runForecastForTenant(1L);

        assertTrue(res.activated());
        assertEquals("ACTIVE", res.status());
        assertEquals(AiModelVersion.ModelStatus.ROLLED_BACK, existing.getStatus());
        assertEquals("SUPERSEDED_BY_NEWER_MODEL", existing.getRollbackReason());
        verify(forecastRepo).saveAll(anyList());
    }

    @Test
    void rollsBackWhenNewModelIsWorseThanActive() {
        stubEligibleTenantQueries(90, 200);
        AiModelVersion existing = new AiModelVersion();
        existing.setId(10L);
        existing.setTenantId(1L);
        existing.setRmse(new BigDecimal("1.2000"));
        existing.setStatus(AiModelVersion.ModelStatus.ACTIVE);

        when(versionRepo.findByTenantIdAndModelTypeAndStatus(1L, AiModelVersion.ModelType.DEMAND_FORECASTING, AiModelVersion.ModelStatus.ACTIVE))
                .thenReturn(Optional.of(existing));
        when(pythonClient.trainDemandForecast(any())).thenReturn(sampleTrainResponse("hgb-v3", "1.5000", "2.1000"));

        ForecastRunResponse res = service.runForecastForTenant(1L);

        assertFalse(res.activated());
        assertEquals("ROLLED_BACK", res.status());
        assertEquals("WORSE_THAN_ACTIVE", res.rollbackReason());
        assertEquals(0, res.forecastRowCount());
        assertEquals(AiModelVersion.ModelStatus.ACTIVE, existing.getStatus());
        verify(forecastRepo, never()).saveAll(any());
    }

    @Test
    void rollsBackWhenNewModelIsWorseThanBaselineTolerance() {
        stubEligibleTenantQueries(90, 200);
        when(versionRepo.findByTenantIdAndModelTypeAndStatus(1L, AiModelVersion.ModelType.DEMAND_FORECASTING, AiModelVersion.ModelStatus.ACTIVE))
                .thenReturn(Optional.empty());
        // baseline = 2.00 -> max allowed = 2.10, new = 2.30 -> rolled back
        when(pythonClient.trainDemandForecast(any())).thenReturn(sampleTrainResponse("hgb-bad", "2.3000", "2.0000"));

        ForecastRunResponse res = service.runForecastForTenant(1L);

        assertFalse(res.activated());
        assertEquals("ROLLED_BACK", res.status());
        assertEquals("WORSE_THAN_BASELINE", res.rollbackReason());
        verify(forecastRepo, never()).saveAll(any());
    }

    @Test
    void blocksColdStartTenantBeforeCallingPython() {
        stubEligibleTenantQueries(15, 12);

        BusinessException ex = assertThrows(BusinessException.class, () -> service.runForecastForTenant(1L));

        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, ex.getHttpStatus());
        assertEquals("INSUFFICIENT_HISTORY_FOR_ML", ex.getErrorCode());
        verifyNoInteractions(pythonClient);
    }

    @Test
    void propagatesEngineUnavailableWithoutMutatingActiveModel() {
        stubEligibleTenantQueries(60, 120);
        when(pythonClient.trainDemandForecast(any()))
                .thenThrow(new BusinessException("down", HttpStatus.SERVICE_UNAVAILABLE, "AI_ENGINE_UNAVAILABLE"));

        BusinessException ex = assertThrows(BusinessException.class, () -> service.runForecastForTenant(1L));

        assertEquals("AI_ENGINE_UNAVAILABLE", ex.getErrorCode());
        verify(versionRepo, never()).save(any());
        verify(forecastRepo, never()).saveAll(any());
    }

    @Test
    void flagsStaleActiveModelOlderThan14DaysInSummaryAndBundle() {
        AiModelVersion oldActive = new AiModelVersion();
        oldActive.setId(5L);
        oldActive.setTenantId(1L);
        oldActive.setVersionNumber("hgb-old");
        oldActive.setAlgorithm("HIST_GBDT_GLOBAL");
        oldActive.setStatus(AiModelVersion.ModelStatus.ACTIVE);
        oldActive.setRmse(new BigDecimal("1.4000"));
        oldActive.setWape(new BigDecimal("18.0000"));
        oldActive.setBaselineRmse(new BigDecimal("2.0000"));
        oldActive.setTrainedAt(FIXED_NOW.minusSeconds(16L * 86400));

        when(versionRepo.findByTenantIdAndModelTypeAndStatus(1L, AiModelVersion.ModelType.DEMAND_FORECASTING, AiModelVersion.ModelStatus.ACTIVE))
                .thenReturn(Optional.of(oldActive));
        when(versionRepo.findFirstByTenantIdAndModelTypeOrderByTrainedAtDescIdDesc(1L, AiModelVersion.ModelType.DEMAND_FORECASTING))
                .thenReturn(Optional.of(oldActive));

        ForecastSummaryResponse summary = service.getSummary(1L);
        assertTrue(summary.hasActiveModel());
        assertTrue(summary.stale());
        assertEquals(new BigDecimal("82.0"), summary.accuracyPct());
        assertEquals(new BigDecimal("30.0"), summary.rmseImprovementPct());

        DemandForecastService.ActiveForecastBundle bundle =
                service.loadActiveForecasts(1L, LocalDate.of(2026, 12, 16), 7);
        assertTrue(bundle.hasActiveModel());
        assertTrue(bundle.stale());
        assertTrue(bundle.forecastsBySku().isEmpty());
        verifyNoInteractions(forecastRepo);
    }

    @Test
    @SuppressWarnings("unchecked")
    void retrainAllActiveTenantsRunsSequentiallyAndIsolatesFailures() {
        when(jdbc.query(contains("FROM tenants t"), eq(Map.of()), any(RowMapper.class)))
                .thenReturn(List.of(1L, 2L));

        DemandForecastService spyService = spy(service);
        doThrow(new BusinessException("short history", HttpStatus.UNPROCESSABLE_ENTITY, "INSUFFICIENT_HISTORY_FOR_ML"))
                .when(spyService).runForecastForTenant(1L);
        doReturn(mock(ForecastRunResponse.class))
                .when(spyService).runForecastForTenant(2L);

        int count = spyService.retrainAllActiveTenants();

        assertEquals(1, count);
        verify(spyService).runForecastForTenant(1L);
        verify(spyService).runForecastForTenant(2L);
    }
}
