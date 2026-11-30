package com.smartomni.ai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.smartomni.ai.dto.advisor.AdvisorSnapshotResponse;
import com.smartomni.ai.dto.advisor.GenerateSnapshotRequest;
import com.smartomni.ai.dto.advisor.UpsertPlanningConfigRequest;
import com.smartomni.ai.dto.advisor.WhatIfSimulationResponse.WhatIfSimulationRequest;
import com.smartomni.ai.dto.calendar.CalendarMonthResponse.CalendarEventItem;
import com.smartomni.common.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.support.KeyHolder;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class InventoryAdvisorServiceTest {

    // 2026-11-30 10:00 VN (GMT+7)
    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-11-30T03:00:00Z"), ZoneOffset.UTC);

    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        objectMapper.registerModule(new JavaTimeModule());
    }

    @Test
    void returnsInsufficientSalesHistoryWhenPeriodExceedsAvailableHistory() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        SalesCalendarService calendar = mock(SalesCalendarService.class);

        // Earliest order 20 days ago (2026-11-11 -> 20 days inclusive of 2026-11-30)
        when(jdbc.queryForObject(contains("earliest_order_at"), any(SqlParameterSource.class), eq(Timestamp.class)))
                .thenReturn(Timestamp.from(Instant.parse("2026-11-11T05:00:00Z")));
        when(jdbc.query(contains("FROM product_skus"), any(SqlParameterSource.class), any(RowMapper.class)))
                .thenReturn(List.of());

        InventoryAdvisorService service = new InventoryAdvisorService(jdbc, calendar, objectMapper, FIXED_CLOCK);
        AdvisorSnapshotResponse res = service.generateSnapshot(1L, 9L, new GenerateSnapshotRequest(90, true));

        assertTrue(res.insufficientHistory());
        assertEquals("INSUFFICIENT_SALES_HISTORY", res.historyErrorCode());
        assertEquals(20, res.availableHistoryDays());
        assertNull(res.id());
        verify(jdbc, never()).update(contains("INSERT INTO ai_advisor_snapshots"), any(), any(KeyHolder.class), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void computesSharedStockMoqRoundingUnmappedUnitsAndCalendarUpliftDelta() throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        SalesCalendarService calendar = mock(SalesCalendarService.class);

        // 45 days of history available
        when(jdbc.queryForObject(contains("earliest_order_at"), any(SqlParameterSource.class), eq(Timestamp.class)))
                .thenReturn(Timestamp.from(Instant.parse("2026-10-17T05:00:00Z")));

        // Active SKUs: SKU 101 has shared stock 60 onHand - 10 reserved = 50 available; SKU 102 has LEFT JOIN null -> 0
        when(jdbc.query(contains("FROM product_skus"), any(SqlParameterSource.class), any(RowMapper.class)))
                .thenAnswer(inv -> {
                    RowMapper<Object> mapper = inv.getArgument(2);
                    ResultSet rs1 = mock(ResultSet.class);
                    when(rs1.getLong("id")).thenReturn(101L);
                    when(rs1.getString("sku_code")).thenReturn("ET-NT-01");
                    when(rs1.getString("display_name")).thenReturn("Túi tote · Tự nhiên");
                    when(rs1.getBigDecimal("base_price")).thenReturn(new BigDecimal("199000"));
                    when(rs1.getInt("available")).thenReturn(50);
                    when(rs1.getInt("on_hand")).thenReturn(60);
                    when(rs1.getInt("reserved")).thenReturn(10);

                    ResultSet rs2 = mock(ResultSet.class);
                    when(rs2.getLong("id")).thenReturn(102L);
                    when(rs2.getString("sku_code")).thenReturn("NEW-02");
                    when(rs2.getString("display_name")).thenReturn("Sản phẩm mới");
                    when(rs2.getBigDecimal("base_price")).thenReturn(new BigDecimal("99000"));
                    when(rs2.getInt("available")).thenReturn(0);
                    when(rs2.getInt("on_hand")).thenReturn(0);
                    when(rs2.getInt("reserved")).thenReturn(0);

                    return List.of(mapper.mapRow(rs1, 0), mapper.mapRow(rs2, 1));
                });

        // Unmapped order lines
        when(jdbc.query(contains("unmapped_lines"), any(SqlParameterSource.class), any(RowMapper.class)))
                .thenAnswer(inv -> {
                    RowMapper<Object> mapper = inv.getArgument(2);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getLong("unmapped_lines")).thenReturn(2L);
                    when(rs.getLong("unmapped_units")).thenReturn(5L);
                    return List.of(mapper.mapRow(rs, 0));
                });

        // Current window sales, previous window units, and planning configs
        doAnswer(inv -> {
            String sql = inv.getArgument(0, String.class);
            RowCallbackHandler rch = inv.getArgument(2);
            if (sql.contains("LOWER(o.platform::text) AS platform")) {
                // SKU 101: 42 Shopee + 28 TikTok = 70 units in 7 days -> baseline velocity = 10.0/day
                ResultSet r1 = mock(ResultSet.class);
                when(r1.getLong("sku_id")).thenReturn(101L);
                when(r1.getString("platform")).thenReturn("shopee");
                when(r1.getLong("units")).thenReturn(42L);
                rch.processRow(r1);

                ResultSet r2 = mock(ResultSet.class);
                when(r2.getLong("sku_id")).thenReturn(101L);
                when(r2.getString("platform")).thenReturn("tiktok_shop");
                when(r2.getLong("units")).thenReturn(28L);
                rch.processRow(r2);
            } else if (sql.contains("GROUP BY oi.sku_id")) {
                ResultSet r = mock(ResultSet.class);
                when(r.getLong("sku_id")).thenReturn(101L);
                when(r.getLong("units")).thenReturn(50L);
                rch.processRow(r);
            } else if (sql.contains("FROM ai_planning_configs")) {
                // SKU 101 override: leadTime=5, safetyUnits=20, moq=12, cost=100000
                ResultSet r = mock(ResultSet.class);
                when(r.getLong("sku_id")).thenReturn(101L);
                when(r.wasNull()).thenReturn(false);
                when(r.getInt("lead_time_days")).thenReturn(5);
                when(r.getInt("safety_stock_days")).thenReturn(3);
                when(r.getInt("safety_stock_units")).thenReturn(20);
                when(r.getInt("moq")).thenReturn(12);
                when(r.getBigDecimal("cost_price")).thenReturn(new BigDecimal("100000"));
                rch.processRow(r);
            }
            return null;
        }).when(jdbc).query(anyString(), any(SqlParameterSource.class), any(RowCallbackHandler.class));

        // Upcoming 12.12 event (3 days inside horizon [2026-11-30..2026-12-12], 13 days total) with +100% uplift
        CalendarEventItem double12 = new CalendarEventItem(
                "platform:2026-double-12", null, "2026-double-12", "platform",
                "Ngày đôi 12.12", "BOTH", "Lịch sàn", null,
                LocalDate.of(2026, 12, 10), LocalDate.of(2026, 12, 12),
                null, new BigDecimal("100"), "ALL", List.of(), null, "JOIN", false, false
        );
        when(calendar.loadActiveEventsInRange(eq(1L), any(), any())).thenReturn(List.of(double12));
        when(jdbc.update(contains("INSERT INTO ai_advisor_snapshots"), any(SqlParameterSource.class), any(KeyHolder.class), any()))
                .thenAnswer(inv -> {
                    KeyHolder kh = inv.getArgument(2);
                    kh.getKeyList().add(Map.of("id", 77L));
                    return 1;
                });

        InventoryAdvisorService service = new InventoryAdvisorService(jdbc, calendar, objectMapper, FIXED_CLOCK);

        // 1. Without calendar uplift: velocity=10, lead=5, safety=20 -> reorderPoint=70, available=50 -> shortage=20 -> MOQ 12 => 24
        AdvisorSnapshotResponse withoutUplift = service.generateSnapshot(1L, 9L, new GenerateSnapshotRequest(7, false));
        assertFalse(withoutUplift.insufficientHistory());
        assertEquals(77L, withoutUplift.id());
        assertEquals(2, withoutUplift.summary().totalActiveSkus());
        assertEquals(5L, withoutUplift.summary().unmappedUnits());

        var skuBase = withoutUplift.products().get(0);
        assertEquals("ET-NT-01", skuBase.skuCode());
        assertEquals(50, skuBase.available());
        assertEquals(10.0, skuBase.baselineVelocity());
        assertEquals(1.0, skuBase.eventMultiplier());
        assertEquals(70, skuBase.reorderPoint());
        assertEquals(20, skuBase.shortage());
        assertEquals(24, skuBase.suggestedReorderQty());
        assertEquals("SKU", skuBase.configSource());
        assertEquals(40.0, skuBase.trendPct());

        // 2. With calendar uplift: 3 days * 100% / 13 horizon days = +23.08% -> multiplier > 1.2 -> higher reorder qty
        AdvisorSnapshotResponse withUplift = service.generateSnapshot(1L, 9L, new GenerateSnapshotRequest(7, true));
        var skuBoosted = withUplift.products().get(0);
        assertTrue(skuBoosted.eventMultiplier() > 1.2);
        assertTrue(skuBoosted.reorderPoint() > skuBase.reorderPoint());
        assertTrue(skuBoosted.suggestedReorderQty() > skuBase.suggestedReorderQty());
        assertEquals(List.of("Ngày đôi 12.12"), skuBoosted.appliedEventNames());
        assertEquals(0, withUplift.products().get(1).available());
        assertEquals("SYSTEM_DEFAULT", withUplift.products().get(1).configSource());
    }

    @Test
    void rejectsUnsupportedPeriodAndInvalidPlanningParams() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        SalesCalendarService calendar = mock(SalesCalendarService.class);
        InventoryAdvisorService service = new InventoryAdvisorService(jdbc, calendar, objectMapper, FIXED_CLOCK);

        BusinessException periodEx = assertThrows(BusinessException.class,
                () -> service.generateSnapshot(1L, 9L, new GenerateSnapshotRequest(14, true)));
        assertEquals("INVALID_PERIOD_DAYS", periodEx.getErrorCode());

        BusinessException moqEx = assertThrows(BusinessException.class,
                () -> service.upsertDefaultPlanningConfig(1L, 9L,
                        new UpsertPlanningConfigRequest(7, 3, null, 0, null)));
        assertEquals("INVALID_MOQ", moqEx.getErrorCode());
    }

    @Test
    @SuppressWarnings("unchecked")
    void simulatesWhatIfCampaignStockoutReorderDeltaAndMargin() throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        SalesCalendarService calendar = mock(SalesCalendarService.class);

        when(jdbc.queryForObject(contains("earliest_order_at"), any(SqlParameterSource.class), eq(Timestamp.class)))
                .thenReturn(Timestamp.from(Instant.parse("2026-10-17T05:00:00Z")));

        when(jdbc.query(contains("FROM product_skus"), any(SqlParameterSource.class), any(RowMapper.class)))
                .thenAnswer(inv -> {
                    RowMapper<Object> rm = inv.getArgument(2);
                    ResultSet r1 = mock(ResultSet.class);
                    when(r1.getLong("id")).thenReturn(101L);
                    when(r1.getString("sku_code")).thenReturn("ET-NT-01");
                    when(r1.getString("display_name")).thenReturn("Túi tote");
                    when(r1.getBigDecimal("base_price")).thenReturn(new BigDecimal("200000"));
                    when(r1.getInt("available")).thenReturn(40);
                    when(r1.getInt("on_hand")).thenReturn(45);
                    when(r1.getInt("reserved")).thenReturn(5);
                    return List.of(rm.mapRow(r1, 0));
                });

        when(jdbc.query(contains("FROM order_finance_snapshots"), any(SqlParameterSource.class), any(RowMapper.class)))
                .thenAnswer(inv -> {
                    RowMapper<Object> rm = inv.getArgument(2);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getBigDecimal("total_merch")).thenReturn(new BigDecimal("10000000"));
                    when(rs.getBigDecimal("total_fees")).thenReturn(new BigDecimal("1000000"));
                    return List.of(rm.mapRow(rs, 0));
                });

        doAnswer(inv -> {
            String sql = inv.getArgument(0, String.class);
            RowCallbackHandler rch = inv.getArgument(2);
            if (sql.contains("LOWER(o.platform::text) AS platform")) {
                // 70 units in 7 days -> baseline 10/day; +100% uplift for 3 days = 20/day -> 60 campaign units > 40 available -> stockout!
                ResultSet r = mock(ResultSet.class);
                when(r.getLong("sku_id")).thenReturn(101L);
                when(r.getString("platform")).thenReturn("shopee");
                when(r.getLong("units")).thenReturn(70L);
                rch.processRow(r);
            } else if (sql.contains("FROM ai_planning_configs")) {
                ResultSet r = mock(ResultSet.class);
                when(r.getLong("sku_id")).thenReturn(101L);
                when(r.wasNull()).thenReturn(false);
                when(r.getInt("lead_time_days")).thenReturn(5);
                when(r.getInt("safety_stock_days")).thenReturn(2);
                when(r.getInt("safety_stock_units")).thenReturn(10);
                when(r.getInt("moq")).thenReturn(10);
                when(r.getBigDecimal("cost_price")).thenReturn(new BigDecimal("100000"));
                rch.processRow(r);
            }
            return null;
        }).when(jdbc).query(anyString(), any(SqlParameterSource.class), any(RowCallbackHandler.class));

        InventoryAdvisorService service = new InventoryAdvisorService(jdbc, calendar, objectMapper, FIXED_CLOCK);
        var res = service.simulateWhatIf(1L, new WhatIfSimulationRequest(
                null, 7, new BigDecimal("100"), 3, new BigDecimal("10")));

        assertEquals(1, res.stockoutRiskCount());
        assertEquals(1, res.items().size());
        var item = res.items().get(0);
        assertTrue(item.willStockoutDuringCampaign());
        assertEquals(60, item.projectedCampaignUnits());
        assertEquals(2.0, item.simulatedCoverDays());
        assertTrue(item.extraReorderUnits() > 0);
        assertEquals("SAFE", item.marginStatus());
        assertEquals(new BigDecimal("10800000"), item.estimatedCampaignRevenue());
    }
}
