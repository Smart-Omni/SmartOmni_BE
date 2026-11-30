package com.smartomni.ai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.smartomni.ai.client.MarketplacePromoInternalClient;
import com.smartomni.ai.client.MarketplacePromoInternalClient.EngagementEnvelope;
import com.smartomni.ai.client.MarketplacePromoInternalClient.LivePromotionItem;
import com.smartomni.ai.client.MarketplacePromoInternalClient.ProductMetricItem;
import com.smartomni.ai.client.MarketplacePromoInternalClient.ReviewCommentItem;
import com.smartomni.ai.dto.advisor.MarginGuardrailResponse.MarginCheckRequest;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class Phase2AdvisorDiagnosticsTest {

    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-11-15T03:00:00Z"), ZoneOffset.UTC);

    @Test
    @SuppressWarnings("unchecked")
    void salesCalendarMergesReadOnlyLiveMarketplacePromotionsIntoMonthView() {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        when(jdbc.query(anyString(), any(SqlParameterSource.class), any(RowMapper.class))).thenReturn(List.of());
        MarketplacePromoInternalClient promoClient = mock(MarketplacePromoInternalClient.class);
        when(promoClient.fetchLivePromotions(1L)).thenReturn(List.of(
                new LivePromotionItem(
                        "shopee-discount:99", "SHOPEE", "LIVESTREAM_DISCOUNT",
                        "Live Deal Tối Thứ 6", null, "ONGOING",
                        Instant.parse("2026-11-15T00:00:00Z"), Instant.parse("2026-11-16T12:00:00Z"),
                        new BigDecimal("15"), null, null, null, true
                ),
                new LivePromotionItem(
                        "tiktok-coupon:88", "TIKTOK_SHOP", "COUPON",
                        "Voucher TikTok 20K", "TT20K", "ONGOING",
                        Instant.parse("2026-11-14T00:00:00Z"), Instant.parse("2026-11-20T00:00:00Z"),
                        null, new BigDecimal("20000"), 100, 35, false
                )
        ));

        SalesCalendarService service = new SalesCalendarService(jdbc, new PlatformCampaignCatalog(), promoClient, FIXED_CLOCK);
        var month = service.getMonth(1L, 2026, 11);

        var liveEvents = month.events().stream().filter(e -> "marketplace_live".equals(e.source())).toList();
        assertEquals(2, liveEvents.size());
        // Sorted by startDate: Nov 14 (TikTok coupon) then Nov 15 (Shopee livestream)
        assertEquals("Voucher sàn", liveEvents.get(0).kind());
        assertTrue(liveEvents.get(0).details().contains("TT20K"));
        assertEquals("Livestream sàn", liveEvents.get(1).kind());
    }

    @Test
    @SuppressWarnings("unchecked")
    void preSaleMarginGuardrailDetectsLossRiskAndLowMarginUsingFinanceFeeRate() throws Exception {
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
        SalesCalendarService calendar = mock(SalesCalendarService.class);
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());

        // Finance snapshots: 10% platform fee rate
        when(jdbc.query(contains("FROM order_finance_snapshots"), any(SqlParameterSource.class), any(RowMapper.class)))
                .thenAnswer(inv -> {
                    RowMapper<Object> rm = inv.getArgument(2);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getBigDecimal("total_merch")).thenReturn(new BigDecimal("10000000"));
                    when(rs.getBigDecimal("total_fees")).thenReturn(new BigDecimal("1000000"));
                    return List.of(rm.mapRow(rs, 0));
                });

        // Two SKUs: SKU 101 base=100,000, cost=75,000 -> at 25% discount: sale=75,000, fee=7,500 -> profit=-7,500 (LOSS_RISK)
        // SKU 102 base=200,000, cost=100,000 -> at 25% discount: sale=150,000, fee=15,000 -> profit=+35,000 (23.3% SAFE)
        when(jdbc.query(contains("FROM product_skus"), any(SqlParameterSource.class), any(RowMapper.class)))
                .thenAnswer(inv -> {
                    RowMapper<Object> rm = inv.getArgument(2);
                    ResultSet r1 = mock(ResultSet.class);
                    when(r1.getLong("id")).thenReturn(101L);
                    when(r1.getString("sku_code")).thenReturn("SKU-LOSS");
                    when(r1.getString("display_name")).thenReturn("Sản phẩm biên mỏng");
                    when(r1.getBigDecimal("base_price")).thenReturn(new BigDecimal("100000"));
                    when(r1.getInt("available")).thenReturn(20);
                    when(r1.getInt("on_hand")).thenReturn(20);
                    when(r1.getInt("reserved")).thenReturn(0);

                    ResultSet r2 = mock(ResultSet.class);
                    when(r2.getLong("id")).thenReturn(102L);
                    when(r2.getString("sku_code")).thenReturn("SKU-SAFE");
                    when(r2.getString("display_name")).thenReturn("Sản phẩm biên tốt");
                    when(r2.getBigDecimal("base_price")).thenReturn(new BigDecimal("200000"));
                    when(r2.getInt("available")).thenReturn(30);
                    when(r2.getInt("on_hand")).thenReturn(30);
                    when(r2.getInt("reserved")).thenReturn(0);
                    return List.of(rm.mapRow(r1, 0), rm.mapRow(r2, 1));
                });

        doAnswer(inv -> {
            RowCallbackHandler rch = inv.getArgument(2);
            ResultSet r1 = mock(ResultSet.class);
            when(r1.getLong("sku_id")).thenReturn(101L);
            when(r1.wasNull()).thenReturn(false);
            when(r1.getInt("lead_time_days")).thenReturn(7);
            when(r1.getInt("safety_stock_days")).thenReturn(3);
            when(r1.getInt("moq")).thenReturn(1);
            when(r1.getBigDecimal("cost_price")).thenReturn(new BigDecimal("75000"));
            rch.processRow(r1);

            ResultSet r2 = mock(ResultSet.class);
            when(r2.getLong("sku_id")).thenReturn(102L);
            when(r2.wasNull()).thenReturn(false);
            when(r2.getInt("lead_time_days")).thenReturn(7);
            when(r2.getInt("safety_stock_days")).thenReturn(3);
            when(r2.getInt("moq")).thenReturn(1);
            when(r2.getBigDecimal("cost_price")).thenReturn(new BigDecimal("100000"));
            rch.processRow(r2);
            return null;
        }).when(jdbc).query(contains("FROM ai_planning_configs"), any(SqlParameterSource.class), any(RowCallbackHandler.class));

        InventoryAdvisorService service = new InventoryAdvisorService(jdbc, calendar, mapper, FIXED_CLOCK);
        var res = service.checkPreSaleMargin(1L, new MarginCheckRequest(null, new BigDecimal("25")));

        assertEquals(new BigDecimal("10.0"), res.avgPlatformFeeRatePct());
        assertEquals("FINANCE_SNAPSHOTS", res.feeRateSource());
        assertEquals(1, res.lossRiskCount());
        assertEquals("LOSS_RISK", res.items().get(0).status());
        assertEquals(new BigDecimal("-7500"), res.items().get(0).netProfitPerUnit());
        assertEquals("SAFE", res.items().get(1).status());
    }

    @Test
    void aiContextBuilderInjectsLivePromosEngagementAndReviews() {
        InventoryAdvisorService advisor = mock(InventoryAdvisorService.class);
        SalesInsightsService sales = mock(SalesInsightsService.class);
        ShopHealthInsightsService health = mock(ShopHealthInsightsService.class);
        SalesCalendarService calendar = mock(SalesCalendarService.class);
        MarketplacePromoInternalClient promoClient = mock(MarketplacePromoInternalClient.class);
        NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);

        when(calendar.loadActiveEventsInRange(eq(1L), any(), any())).thenReturn(List.of());
        when(promoClient.fetchLivePromotions(1L)).thenReturn(List.of(
                new LivePromotionItem("shopee-voucher:1", "SHOPEE", "VOUCHER", "Giảm 10%", "SALE10", "ACTIVE",
                        Instant.parse("2026-11-15T00:00:00Z"), Instant.parse("2026-11-20T00:00:00Z"),
                        new BigDecimal("10"), null, 50, 12, false)
        ));
        when(promoClient.fetchEngagement(1L)).thenReturn(new EngagementEnvelope(
                List.of(new ProductMetricItem(5001L, 1200L, 80L, 25L, new BigDecimal("4.6"), 10)),
                List.of(new ReviewCommentItem(901L, 5001L, "SP-1", 2, "Hộp hơi móp", 1763164800L))
        ));
        when(jdbc.queryForObject(contains("redirect_click_events"), any(SqlParameterSource.class), eq(Long.class)))
                .thenReturn(145L);
        when(advisor.computeAveragePlatformFeeRate(1L))
                .thenReturn(new InventoryAdvisorService.FeeRateEstimate(new BigDecimal("11.5"), "FINANCE_SNAPSHOTS"));

        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        AiContextBuilder builder = new AiContextBuilder(advisor, sales, health, calendar, promoClient, jdbc, mapper, FIXED_CLOCK);

        var built = builder.build(1L, "Tại sao tỉ lệ chuyển đổi giảm?", "gemini-3.5-flash-lite");
        assertTrue(built.systemInstruction().contains("SALE10"));
        assertTrue(built.systemInstruction().contains("Hộp hơi móp"));
        assertTrue(built.systemInstruction().contains("storefrontRedirectClicks30d"));
        assertEquals(1, built.contextMeta().get("livePromoCount"));
    }
}
