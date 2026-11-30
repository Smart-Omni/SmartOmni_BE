package com.smartomni.ai.service;

import com.smartomni.ai.dto.insights.SalesInsightsResponse;
import com.smartomni.common.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SalesInsightsServiceTest {

    @Test
    void rejectsUnsupportedPeriodDays() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        SalesInsightsService service = new SalesInsightsService(jdbc, Clock.fixed(Instant.parse("2026-11-28T03:00:00Z"), Clock.systemUTC().getZone()));

        BusinessException ex = assertThrows(BusinessException.class, () -> service.getSalesInsights(1L, 14));
        assertEquals("INVALID_PERIOD", ex.getErrorCode());
    }

    @Test
    void computes7DaySalesInsightsAndPeriodLabelInGmtPlus7() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        // 2026-11-28T03:00:00Z = 2026-11-28 10:00 GMT+7 -> 7-day window 22/11/2026 - 28/11/2026
        Clock fixed = Clock.fixed(Instant.parse("2026-11-28T03:00:00Z"), Clock.systemUTC().getZone());
        SalesInsightsService service = new SalesInsightsService(jdbc, fixed);

        doNothing().when(jdbc).query(anyString(), any(SqlParameterSource.class), any(RowCallbackHandler.class));
        when(jdbc.query(anyString(), any(SqlParameterSource.class), any(RowMapper.class))).thenReturn(List.of());
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(BigDecimal.class))).thenReturn(BigDecimal.ZERO);
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), any(RowMapper.class)))
                .thenReturn(new SalesInsightsResponse.DeductionsBreakdown(
                        new BigDecimal("10000"), new BigDecimal("5000"), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                        new BigDecimal("15000"), BigDecimal.ZERO, false, 1L));

        SalesInsightsResponse res = service.getSalesInsights(1L, 7);

        assertEquals(7, res.periodDays());
        assertEquals("22/11/2026 – 28/11/2026", res.periodLabel());
        assertEquals("Asia/Ho_Chi_Minh", res.timezone());
        assertEquals(7, res.chart().size());
        assertEquals(7, res.shopee().orderSeries().size());
        assertEquals(7, res.tiktok().orderSeries().size());
        assertEquals(new BigDecimal("10000"), res.shopee().deductions().platformFees());
    }

    @Test
    void computesCustomDateTimeRangeAndRejectsInvalidRange() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        Clock fixed = Clock.fixed(Instant.parse("2026-11-28T03:00:00Z"), Clock.systemUTC().getZone());
        SalesInsightsService service = new SalesInsightsService(jdbc, fixed);

        Instant from = Instant.parse("2026-11-26T00:00:00Z");
        Instant to = Instant.parse("2026-11-28T00:00:00Z");
        BusinessException invalid = assertThrows(BusinessException.class, () -> service.getSalesInsights(1L, 7, to, from));
        assertEquals("INVALID_DATE_RANGE", invalid.getErrorCode());

        doNothing().when(jdbc).query(anyString(), any(SqlParameterSource.class), any(RowCallbackHandler.class));
        when(jdbc.query(anyString(), any(SqlParameterSource.class), any(RowMapper.class))).thenReturn(List.of());
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(BigDecimal.class))).thenReturn(BigDecimal.ZERO);
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), any(RowMapper.class)))
                .thenReturn(new SalesInsightsResponse.DeductionsBreakdown(
                        null, null, BigDecimal.ZERO, null, null, null, BigDecimal.ZERO, BigDecimal.ZERO, true, 0L));

        SalesInsightsResponse res = service.getSalesInsights(1L, 7, from, to);
        assertEquals(2, res.periodDays());
        assertEquals("26/11/2026 07:00 – 28/11/2026 07:00", res.periodLabel());
        assertEquals(8, res.chart().size());
    }

    @Test
    void computesExtendedPresetPeriodDaysSuchAs365And1095() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        Clock fixed = Clock.fixed(Instant.parse("2026-11-28T03:00:00Z"), Clock.systemUTC().getZone());
        SalesInsightsService service = new SalesInsightsService(jdbc, fixed);

        doNothing().when(jdbc).query(anyString(), any(SqlParameterSource.class), any(RowCallbackHandler.class));
        when(jdbc.query(anyString(), any(SqlParameterSource.class), any(RowMapper.class))).thenReturn(List.of());
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(BigDecimal.class))).thenReturn(BigDecimal.ZERO);
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), any(RowMapper.class)))
                .thenReturn(new SalesInsightsResponse.DeductionsBreakdown(
                        null, null, BigDecimal.ZERO, null, null, null, BigDecimal.ZERO, BigDecimal.ZERO, true, 0L));

        SalesInsightsResponse res365 = service.getSalesInsights(1L, 365);
        assertEquals(365, res365.periodDays());
        assertEquals("29/11/2025 – 28/11/2026", res365.periodLabel());
        assertEquals(6, res365.chart().size());

        SalesInsightsResponse res3y = service.getSalesInsights(1L, 1095);
        assertEquals(1095, res3y.periodDays());
        assertEquals(6, res3y.chart().size());
    }

    @Test
    void marksDeductionsEstimatedWhenSnapshotCoverageIsPartial() throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        Clock fixed = Clock.fixed(Instant.parse("2026-11-28T03:00:00Z"), Clock.systemUTC().getZone());
        SalesInsightsService service = new SalesInsightsService(jdbc, fixed);

        doNothing().when(jdbc).query(anyString(), any(SqlParameterSource.class), any(RowCallbackHandler.class));
        when(jdbc.query(anyString(), any(SqlParameterSource.class), any(RowMapper.class))).thenAnswer(inv -> {
            String sql = inv.getArgument(0, String.class);
            if (sql.contains("FROM orders") && sql.contains("merch_val")) {
                RowMapper<?> mapper = inv.getArgument(2);
                var rs = mock(java.sql.ResultSet.class);
                when(rs.getString("status")).thenReturn("completed");
                when(rs.getBigDecimal("merch_val")).thenReturn(new BigDecimal("280000"));
                when(rs.getTimestamp("order_ts")).thenReturn(java.sql.Timestamp.from(Instant.parse("2026-11-27T04:00:00Z")));
                // Two eligible orders in the period
                return List.of(mapper.mapRow(rs, 0), mapper.mapRow(rs, 1));
            }
            return List.of();
        });
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(BigDecimal.class))).thenReturn(BigDecimal.ZERO);
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), any(RowMapper.class))).thenAnswer(inv -> {
            RowMapper<?> mapper = inv.getArgument(2);
            var rs = mock(java.sql.ResultSet.class);
            // Only 1 of 2 orders has a settled snapshot (any_estimated = false, snap_count = 1 < eligibleCount = 2)
            when(rs.getLong("snap_count")).thenReturn(1L);
            when(rs.getBigDecimal("platform_fees")).thenReturn(new BigDecimal("32200"));
            when(rs.getBigDecimal("seller_shipping_cost")).thenReturn(new BigDecimal("5000"));
            when(rs.getBigDecimal("seller_return_refund")).thenReturn(BigDecimal.ZERO);
            when(rs.getBigDecimal("reverse_shipping_fee")).thenReturn(BigDecimal.ZERO);
            when(rs.getBigDecimal("tax_amount")).thenReturn(new BigDecimal("4200"));
            when(rs.getBigDecimal("other_adjustments")).thenReturn(BigDecimal.ZERO);
            when(rs.getBoolean("any_estimated")).thenReturn(false);
            return mapper.mapRow(rs, 0);
        });

        SalesInsightsResponse res = service.getSalesInsights(1L, 7);
        assertEquals(2L, res.tiktok().orders());
        assertEquals(1L, res.tiktok().deductions().snapshotCoverageCount());
        assertTrue(res.tiktok().deductions().estimated());
        assertEquals(new BigDecimal("32200"), res.tiktok().deductions().platformFees());
    }

    @Test
    void fallsBackChannelAndTotalRefundsToSnapshotBuyerRefundsWhenReturnsTableIsEmpty() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        Clock fixed = Clock.fixed(Instant.parse("2026-11-28T03:00:00Z"), Clock.systemUTC().getZone());
        SalesInsightsService service = new SalesInsightsService(jdbc, fixed);

        doNothing().when(jdbc).query(anyString(), any(SqlParameterSource.class), any(RowCallbackHandler.class));
        when(jdbc.query(anyString(), any(SqlParameterSource.class), any(RowMapper.class))).thenReturn(List.of());
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(BigDecimal.class))).thenReturn(BigDecimal.ZERO);
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), any(RowMapper.class)))
                .thenReturn(new SalesInsightsResponse.DeductionsBreakdown(
                        new BigDecimal("10000"), BigDecimal.ZERO, new BigDecimal("754000"), BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                        new BigDecimal("764000"), BigDecimal.ZERO, false, 2L))
                .thenReturn(new SalesInsightsResponse.DeductionsBreakdown(
                        null, null, BigDecimal.ZERO, null, null, null, BigDecimal.ZERO, BigDecimal.ZERO, true, 0L));

        SalesInsightsResponse res = service.getSalesInsights(1L, 30);

        assertEquals(new BigDecimal("754000"), res.shopee().refunds());
        assertEquals(new BigDecimal("754000"), res.totalRefunds());
    }
}
