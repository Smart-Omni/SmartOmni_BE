package com.smartomni.integration.client.shopee;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartomni.integration.service.shopee.ShopeeShopApiExecutor;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ShopeeDiscountClientTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void parsesDiscountListIncludingLivestreamSource() throws Exception {
        ShopeeShopApiExecutor executor = mock(ShopeeShopApiExecutor.class);
        var json = mapper.readTree("""
                {
                  "more": false,
                  "discount_list": [
                    {
                      "discount_id": 1001,
                      "discount_name": "Flash Sale Cuối Tuần",
                      "start_time": 1764460800,
                      "end_time": 1764547200,
                      "status": "ongoing",
                      "source": 7
                    },
                    {
                      "discount_id": 1002,
                      "discount_name": "Giảm giá thường",
                      "start_time": 1764633600,
                      "end_time": 1764720000,
                      "status": "upcoming",
                      "source": 1
                    }
                  ]
                }
                """);
        when(executor.call(eq(10L), eq("GET"), eq("/api/v2/discount/get_discount_list"), anyMap(), isNull()))
                .thenReturn(json);

        ShopeeDiscountClient client = new ShopeeDiscountClient(executor);
        var list = client.listDiscounts(10L, "all");

        assertEquals(2, list.size());
        assertEquals("Flash Sale Cuối Tuần", list.get(0).discountName());
        assertTrue(list.get(0).isLivestream());
        assertFalse(list.get(1).isLivestream());
    }

    @Test
    void parsesItemExtraInfoAndBuyerComments() throws Exception {
        ShopeeShopApiExecutor executor = mock(ShopeeShopApiExecutor.class);
        when(executor.call(eq(10L), eq("GET"), eq("/api/v2/product/get_item_extra_info"), anyMap(), isNull()))
                .thenReturn(mapper.readTree("""
                        {
                          "item_list": [
                            { "item_id": 5001, "sale": 42, "views": 1200, "likes": 85, "rating_star": 4.8, "comment_count": 19 }
                          ]
                        }
                        """));
        when(executor.call(eq(10L), eq("GET"), eq("/api/v2/product/get_comment"), anyMap(), isNull()))
                .thenReturn(mapper.readTree("""
                        {
                          "more": false,
                          "item_comment_list": [
                            { "comment_id": 9001, "order_sn": "SP-1", "item_id": 5001, "model_id": 0, "buyer_username": "minh", "rating_star": 2, "comment": "Đóng gói hơi móp", "create_time": 1764460800 }
                          ]
                        }
                        """));

        ShopeeProductMetricsClient metricsClient = new ShopeeProductMetricsClient(executor);
        var extra = metricsClient.getItemExtraInfo(10L, java.util.List.of(5001L));
        var comments = metricsClient.getRecentComments(10L, 10);

        assertEquals(1, extra.size());
        assertEquals(1200L, extra.get(0).views());
        assertEquals(42L, extra.get(0).sale());
        assertEquals(1, comments.size());
        assertEquals(2, comments.get(0).ratingStar());
        assertEquals("Đóng gói hơi móp", comments.get(0).comment());
    }
}
