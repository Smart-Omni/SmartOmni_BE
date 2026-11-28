package com.smartomni.integration.client.shopee;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartomni.integration.config.ShopeeProperties;
import com.smartomni.integration.dto.shopee.ShopeeAccountHealthDto;
import com.smartomni.integration.service.shopee.ShopeeShopApiExecutor;
import com.smartomni.integration.service.shopee.ShopeeTokenService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("ShopeeAccountHealthClient Unit Tests")
class ShopeeAccountHealthClientTest {

    private static final Instant NOW = Instant.parse("2026-11-28T00:00:00Z");
    private FakeShopeeTransport transport;
    private ShopeeAccountHealthClient client;

    @BeforeEach
    void setUp() {
        ShopeeProperties properties = new ShopeeProperties();
        properties.setPartnerId(1001141L);
        properties.setPartnerKey("shopee_mock_secret_key_2026");
        properties.setBaseUrl("http://shopee-simulator.test:8080");

        ShopeeTokenService tokenService = mock(ShopeeTokenService.class);
        when(tokenService.credentials(anyLong()))
                .thenReturn(new ShopeeTokenService.Credentials("AT-valid-123", 727720655L, 1L));

        ObjectMapper mapper = new ObjectMapper();
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

        transport = new FakeShopeeTransport(s -> {
            String path = s.uri().getPath();
            if (path.contains("/account_health/get_shop_performance")) {
                return FakeShopeeTransport.ok("""
                    {
                      "overall_performance":{"rating":3,"fulfillment_failed":0,"listing_failed":0,"custom_service_failed":1},
                      "metric_list":[
                        {"metric_type":1,"metric_id":1,"metric_name":"late_shipment_rate","current_period":6.8,"last_period":7.1,"unit":2,"target":{"value":10,"comparator":"<"}},
                        {"metric_type":1,"metric_id":3,"metric_name":"non_fulfillment_rate","current_period":1.9,"last_period":2.2,"unit":2,"target":{"value":10,"comparator":"<"}}
                      ]
                    }
                    """);
            }
            if (path.contains("/account_health/get_metric_source_detail")) {
                return FakeShopeeTransport.ok("""
                    {"metric_id":1,"total_count":11}
                    """);
            }
            if (path.contains("/account_health/get_penalty_point_history")) {
                return FakeShopeeTransport.ok("""
                    {"total_count":1,"penalty_point_list":[
                      {"reference_id":101,"violation_type":5,"original_point_num":2,"latest_point_num":2,"issue_time":1795000000}
                    ]}
                    """);
            }
            if (path.contains("/account_health/get_punishment_history")) {
                return FakeShopeeTransport.ok("""
                    {"total_count":0,"punishment_list":[]}
                    """);
            }
            if (path.contains("/account_health/get_late_orders")) {
                return FakeShopeeTransport.ok("""
                    {"total_count":2,"late_order_list":[
                      {"order_sn":"261128LATE1","shipping_deadline":1795000000,"late_by_days":1}
                    ]}
                    """);
            }
            return new ShopeeHttpTransport.Response(404, "{\"error\":\"not_found\"}");
        });

        ShopeeShopApiExecutor executor = new ShopeeShopApiExecutor(tokenService, properties, transport, clock, mapper);
        client = new ShopeeAccountHealthClient(executor);
    }

    @Test
    void fetchSnapshotReturnsAvailableMetricsWhenShopeeResponds() {
        ShopeeAccountHealthDto dto = client.fetchSnapshot(1L);
        assertEquals("AVAILABLE", dto.state());
        assertEquals(3, dto.overallRating());
        assertEquals(2, dto.totalPenaltyPoints());
        assertEquals(2, dto.totalLateOrders());
        assertEquals(2, dto.metrics().size());
        assertEquals(new BigDecimal("6.8"), dto.metrics().get(0).currentPeriod());
        assertEquals(11, dto.metrics().get(0).affectedCount());
    }

    @Test
    void fetchSnapshotReturnsUnavailableWhenShopeeApiFails() {
        ShopeeProperties properties = new ShopeeProperties();
        properties.setPartnerId(1001141L);
        properties.setPartnerKey("shopee_mock_secret_key_2026");
        properties.setBaseUrl("http://shopee-simulator.test:8080");
        ShopeeTokenService tokenService = mock(ShopeeTokenService.class);
        when(tokenService.credentials(anyLong()))
                .thenReturn(new ShopeeTokenService.Credentials("AT-valid-123", 727720655L, 1L));
        FakeShopeeTransport failing = new FakeShopeeTransport(s ->
                new ShopeeHttpTransport.Response(500, "{\"error\":\"error_server\",\"message\":\"down\"}"));
        ShopeeAccountHealthClient failingClient = new ShopeeAccountHealthClient(
                new ShopeeShopApiExecutor(tokenService, properties, failing, Clock.fixed(NOW, ZoneOffset.UTC), new ObjectMapper()));

        ShopeeAccountHealthDto dto = failingClient.fetchSnapshot(1L);
        assertEquals("UNAVAILABLE", dto.state());
        assertNotNull(dto.unavailableReason());
        assertTrue(dto.metrics().isEmpty());
    }
}
