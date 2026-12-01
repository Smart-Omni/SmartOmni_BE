package com.smartomni.ai.service;

import com.smartomni.ai.client.ShopeeAccountHealthInternalClient;
import com.smartomni.ai.client.ShopeeAccountHealthInternalClient.MetricItem;
import com.smartomni.ai.client.ShopeeAccountHealthInternalClient.PenaltyRecord;
import com.smartomni.ai.client.ShopeeAccountHealthInternalClient.Snapshot;
import com.smartomni.ai.dto.insights.ShopHealthInsightsResponse;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ShopHealthInsightsServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-28T10:00:00Z");

    @Test
    void shopeeUnavailableDoesNotFallbackToSqlCalculation() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        doAnswer(inv -> {
            RowCallbackHandler rch = inv.getArgument(2);
            var rs = mock(java.sql.ResultSet.class);
            when(rs.getString("platform")).thenReturn("shopee");
            when(rs.getBoolean("active")).thenReturn(true);
            rch.processRow(rs);
            return null;
        }).when(jdbc).query(anyString(), any(SqlParameterSource.class), any(RowCallbackHandler.class));
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(Integer.class))).thenReturn(3);

        ShopeeAccountHealthInternalClient client = mock(ShopeeAccountHealthInternalClient.class);
        when(client.fetchSnapshot(1L)).thenReturn(Snapshot.unavailable("Shopee API timeout"));

        ShopHealthInsightsService service = new ShopHealthInsightsService(jdbc, client, Clock.fixed(NOW, ZoneOffset.UTC));
        ShopHealthInsightsResponse res = service.getShopHealth(1L);

        assertEquals("UNAVAILABLE", res.shopee().state());
        assertEquals("Shopee API timeout", res.shopee().unavailableReason());
        assertNull(res.shopee().lsr().currentPeriod());
        assertNull(res.shopee().nfr().currentPeriod());
        assertEquals(3, res.shopee().dueSoon());
    }

    @Test
    void shopeeAvailableMapsOfficialMetricsAndPenaltyPoints() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        doAnswer(inv -> {
            RowCallbackHandler rch = inv.getArgument(2);
            var rs = mock(java.sql.ResultSet.class);
            when(rs.getString("platform")).thenReturn("shopee");
            when(rs.getBoolean("active")).thenReturn(true);
            rch.processRow(rs);
            return null;
        }).when(jdbc).query(anyString(), any(SqlParameterSource.class), any(RowCallbackHandler.class));
        when(jdbc.queryForObject(anyString(), any(SqlParameterSource.class), eq(Integer.class))).thenReturn(2);

        ShopeeAccountHealthInternalClient client = mock(ShopeeAccountHealthInternalClient.class);
        when(client.fetchSnapshot(1L)).thenReturn(new Snapshot(
                "AVAILABLE", null, 3, 0, 0, 1,
                List.of(
                        new MetricItem(1L, 1, "late_shipment_rate", new BigDecimal("6.8"), new BigDecimal("7.1"), 2, BigDecimal.TEN, "<", 11),
                        new MetricItem(3L, 1, "non_fulfillment_rate", new BigDecimal("1.9"), new BigDecimal("2.2"), 2, BigDecimal.TEN, "<", 3)
                ),
                List.of(new PenaltyRecord(99L, 5, 2, 2, 1795000000L)),
                2, List.of(), List.of(), 2
        ));

        ShopHealthInsightsService service = new ShopHealthInsightsService(jdbc, client, Clock.fixed(NOW, ZoneOffset.UTC));
        ShopHealthInsightsResponse res = service.getShopHealth(1L);

        assertEquals("AVAILABLE", res.shopee().state());
        assertEquals(2, res.shopee().penaltyPoints());
        assertEquals(new BigDecimal("6.8"), res.shopee().lsr().currentPeriod());
        assertEquals(11, res.shopee().lsr().affectedCount());
        assertEquals(new BigDecimal("1.9"), res.shopee().nfr().currentPeriod());
    }

    @Test
    void reasonClassificationMapsPlatformCodesDeterministically() {
        assertEquals("Shop hết hàng", ShopHealthInsightsService.classifyCancelReason("SELLER", "OUT_OF_STOCK"));
        assertEquals("Vận chuyển / nền tảng hủy", ShopHealthInsightsService.classifyCancelReason("SYSTEM", "LOGISTICS_PICKUP_FAILED"));
        assertEquals("Người mua đổi ý", ShopHealthInsightsService.classifyCancelReason("BUYER", "CHANGED_MIND"));
        assertEquals("Sản phẩm lỗi / hư hỏng", ShopHealthInsightsService.classifyReturnReason("PHYSICAL_DMG"));
        assertEquals("Sản phẩm lỗi / hư hỏng", ShopHealthInsightsService.classifyReturnReason("DAMAGED_FAULTY"));
        assertEquals("Không đúng mô tả", ShopHealthInsightsService.classifyReturnReason("NOT_AS_DESCRIBED"));
        assertEquals("Giao sai / thiếu sản phẩm", ShopHealthInsightsService.classifyReturnReason("ITEM_MISSING"));
        assertEquals("Người mua đổi ý / khác", ShopHealthInsightsService.classifyReturnReason("CHANGE_OF_MIND"));
    }
}
