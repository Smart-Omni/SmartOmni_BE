package com.smartomni.ai.controller;

import com.smartomni.ai.dto.forecast.ForecastRunResponse;
import com.smartomni.ai.dto.forecast.ForecastSummaryResponse;
import com.smartomni.ai.entity.DemandForecast;
import com.smartomni.ai.service.DemandForecastService;
import com.smartomni.common.dto.ApiResponse;
import com.smartomni.common.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@DisplayName("DemandForecastController Unit Tests")
class DemandForecastControllerTest {

    private DemandForecastService service;
    private DemandForecastController controller;

    @BeforeEach
    void setUp() {
        service = mock(DemandForecastService.class);
        controller = new DemandForecastController(service);
        TenantContext.setTenantId(1L);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void runForecastReturnsMetricsAndStatus() {
        ForecastRunResponse runRes = new ForecastRunResponse(
                1L, 9L, "hgb-v1", "HIST_GBDT_GLOBAL", "ACTIVE", true, null,
                new BigDecimal("1.4000"), new BigDecimal("0.9000"), new BigDecimal("18.0000"),
                new BigDecimal("2.0000"), new BigDecimal("1.5000"), new BigDecimal("28.0000"),
                new BigDecimal("30.0"), 1000, 12, 90, 720, 2, Instant.now());
        when(service.runForecastForTenant(1L)).thenReturn(runRes);

        ApiResponse<ForecastRunResponse> response = controller.runForecast();

        assertNotNull(response);
        assertTrue(response.isSuccess());
        assertEquals("hgb-v1", response.getData().versionNumber());
        assertTrue(response.getData().activated());
        verify(service).runForecastForTenant(1L);
    }

    @Test
    void getSummaryReturnsActiveModelSummary() {
        ForecastSummaryResponse summary = new ForecastSummaryResponse(
                true, false, 14, 9L, "hgb-v1", "HIST_GBDT_GLOBAL", "ACTIVE", Instant.now(),
                new BigDecimal("1.4000"), new BigDecimal("0.9000"), new BigDecimal("18.0000"), new BigDecimal("82.0"),
                new BigDecimal("2.0000"), new BigDecimal("1.5000"), new BigDecimal("28.0000"), new BigDecimal("30.0"),
                1000, 12, 90, List.of(), List.of(), null);
        when(service.getSummary(1L)).thenReturn(summary);

        ApiResponse<ForecastSummaryResponse> response = controller.getSummary();

        assertNotNull(response);
        assertTrue(response.getData().hasActiveModel());
        assertEquals(new BigDecimal("82.0"), response.getData().accuracyPct());
        verify(service).getSummary(1L);
    }

    @Test
    void getForecastsWithDefaultParams() {
        DemandForecast df = new DemandForecast();
        df.setSkuId(55L);
        df.setForecastDate(LocalDate.now());
        df.setPredictedQuantity(new BigDecimal("15.0000"));

        when(service.getForecastsForSku(1L, 55L, null, null)).thenReturn(List.of(df));

        ApiResponse<List<DemandForecast>> response = controller.getForecasts(55L, null, null);

        assertNotNull(response);
        assertEquals(1, response.getData().size());
        assertEquals(new BigDecimal("15.0000"), response.getData().get(0).getPredictedQuantity());
        verify(service).getForecastsForSku(1L, 55L, null, null);
    }

    @Test
    void getForecastsWithFromAndDays() {
        LocalDate fromDate = LocalDate.parse("2026-11-20");
        DemandForecast df = new DemandForecast();
        df.setSkuId(55L);
        df.setForecastDate(fromDate);
        df.setPredictedQuantity(new BigDecimal("25.5000"));

        when(service.getForecastsForSku(1L, 55L, fromDate, 7)).thenReturn(List.of(df));

        ApiResponse<List<DemandForecast>> response = controller.getForecasts(55L, fromDate, 7);

        assertNotNull(response);
        assertEquals(1, response.getData().size());
        verify(service).getForecastsForSku(1L, 55L, fromDate, 7);
    }
}
