package com.smartomni.ai.service;

import com.smartomni.ai.dto.calendar.CalendarDecisionRequest;
import com.smartomni.ai.dto.calendar.CalendarMonthResponse;
import com.smartomni.ai.dto.calendar.EventImpactResponse;
import com.smartomni.ai.dto.calendar.UpsertShopEventRequest;
import com.smartomni.common.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SalesCalendarServiceTest {

    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-11-30T03:00:00Z"), ZoneOffset.UTC);

    @Test
    void returnsMonthlyTemplatesWithSavedDecisions() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        doAnswer(inv -> {
            String sql = inv.getArgument(0, String.class);
            if (sql.contains("FROM sales_calendar_decisions")) {
                RowCallbackHandler rch = inv.getArgument(2);
                ResultSet rs = mock(ResultSet.class);
                when(rs.getString("template_key")).thenReturn("2026-double-11");
                when(rs.getString("decision")).thenReturn("JOIN");
                when(rs.getBigDecimal("expected_uplift_pct")).thenReturn(new BigDecimal("95"));
                when(rs.getString("notes")).thenReturn("Đẩy ads mạnh");
                rch.processRow(rs);
            }
            return null;
        }).when(jdbc).query(anyString(), any(SqlParameterSource.class), any(RowCallbackHandler.class));
        when(jdbc.query(anyString(), any(SqlParameterSource.class), any(RowMapper.class))).thenReturn(List.of());

        SalesCalendarService service = new SalesCalendarService(jdbc, new PlatformCampaignCatalog(), FIXED_CLOCK);
        CalendarMonthResponse res = service.getMonth(1L, 2026, 11);

        assertEquals(2026, res.year());
        assertEquals(11, res.month());
        var double11 = res.events().stream().filter(e -> "2026-double-11".equals(e.templateKey())).findFirst().orElseThrow();
        assertEquals("JOIN", double11.decision());
        assertEquals(new BigDecimal("95"), double11.expectedUpliftPct());
        assertTrue(double11.isPast());
    }

    @Test
    void deleteShopEventRemovesPromotionItemsBeforePromotionEvents() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForObject(contains("FROM promotion_events"), any(SqlParameterSource.class), eq(Integer.class)))
                .thenReturn(1);

        SalesCalendarService service = new SalesCalendarService(jdbc, new PlatformCampaignCatalog(), FIXED_CLOCK);
        service.deleteShopEvent(1L, 42L);

        InOrder order = inOrder(jdbc);
        order.verify(jdbc).update(contains("DELETE FROM promotion_items"), any(SqlParameterSource.class));
        order.verify(jdbc).update(contains("DELETE FROM promotion_events"), any(SqlParameterSource.class));
    }

    @Test
    void rejectsShopEventWithSkuScopeWhenSkusDoNotBelongToTenant() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.queryForObject(contains("FROM product_skus"), any(SqlParameterSource.class), eq(Integer.class)))
                .thenReturn(1);

        SalesCalendarService service = new SalesCalendarService(jdbc, new PlatformCampaignCatalog(), FIXED_CLOCK);
        UpsertShopEventRequest req = new UpsertShopEventRequest(
                "Livestream cuối tuần", "BOTH", "Livestream",
                LocalDate.of(2026, 12, 5), LocalDate.of(2026, 12, 5),
                new BigDecimal("15"), new BigDecimal("50"), "SKU", List.of(10L, 99L), "Ghi chú"
        );

        BusinessException ex = assertThrows(BusinessException.class, () -> service.createShopEvent(1L, 7L, req));
        assertEquals("INVALID_SKU_IDS", ex.getErrorCode());
    }

    @Test
    void upcomingEventImpactReturnsUpcomingNoDataWithoutOrderQuery() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.query(anyString(), any(SqlParameterSource.class), any(RowMapper.class))).thenReturn(List.of());

        SalesCalendarService service = new SalesCalendarService(jdbc, new PlatformCampaignCatalog(), FIXED_CLOCK);
        EventImpactResponse impact = service.computeEventImpact(1L, "platform:2026-double-12");

        assertEquals("UPCOMING_NO_DATA", impact.state());
        assertEquals(0, impact.eventOrders());
    }

    @Test
    void computesPastEventRevenueUpliftAgainstCleanBaseline() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.query(anyString(), any(SqlParameterSource.class), any(RowMapper.class))).thenReturn(List.of());
        doAnswer(inv -> {
            String sql = inv.getArgument(0, String.class);
            if (sql.contains("AS vn_date")) {
                RowCallbackHandler rch = inv.getArgument(2);
                // Event day: 2026-11-11 -> 2,000,000 VND, 10 orders
                ResultSet rs1 = mock(ResultSet.class);
                when(rs1.getDate("vn_date")).thenReturn(Date.valueOf(LocalDate.of(2026, 11, 11)));
                when(rs1.getLong("order_cnt")).thenReturn(10L);
                when(rs1.getLong("unit_cnt")).thenReturn(15L);
                when(rs1.getBigDecimal("rev")).thenReturn(new BigDecimal("2000000"));
                rch.processRow(rs1);

                // Baseline: 14 days total = 14,000,000 -> daily avg 1,000,000 VND -> +100.0% uplift
                ResultSet rs2 = mock(ResultSet.class);
                when(rs2.getDate("vn_date")).thenReturn(Date.valueOf(LocalDate.of(2026, 11, 10)));
                when(rs2.getLong("order_cnt")).thenReturn(70L);
                when(rs2.getLong("unit_cnt")).thenReturn(100L);
                when(rs2.getBigDecimal("rev")).thenReturn(new BigDecimal("14000000"));
                rch.processRow(rs2);
            }
            return null;
        }).when(jdbc).query(anyString(), any(SqlParameterSource.class), any(RowCallbackHandler.class));

        SalesCalendarService service = new SalesCalendarService(jdbc, new PlatformCampaignCatalog(), FIXED_CLOCK);
        EventImpactResponse impact = service.computeEventImpact(1L, "platform:2026-double-11");

        assertEquals("AVAILABLE", impact.state());
        assertEquals("CLEAN", impact.baselineQuality());
        assertEquals(1, impact.eventDays());
        assertEquals(14, impact.baselineDays());
        assertEquals(new BigDecimal("2000000"), impact.eventDailyRevenue());
        assertEquals(new BigDecimal("1000000"), impact.baselineDailyRevenue());
        assertEquals(new BigDecimal("100.0"), impact.revenueUpliftPct());
    }

    @Test
    void upsertsDecisionForValidTemplateKey() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        SalesCalendarService service = new SalesCalendarService(jdbc, new PlatformCampaignCatalog(), FIXED_CLOCK);

        var item = service.upsertDecision(1L, 7L, "2026-double-12",
                new CalendarDecisionRequest("join", new BigDecimal("60"), "Chuẩn bị sẵn hàng"));

        assertEquals("JOIN", item.decision());
        assertEquals(new BigDecimal("60"), item.expectedUpliftPct());
        verify(jdbc).update(contains("INSERT INTO sales_calendar_decisions"), any(SqlParameterSource.class));
    }
}
