package com.smartomni.integration.client.shopee;

import com.fasterxml.jackson.databind.JsonNode;
import com.smartomni.integration.service.shopee.ShopeeShopApiExecutor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Read-only client for Shopee Open API v2 Discount endpoints
 * ({@code get_discount_list}, {@code get_discount}), including {@code source=7} Livestream discounts.
 */
@Component
@RequiredArgsConstructor
public class ShopeeDiscountClient {

    public static final int SOURCE_LIVESTREAM = 7;
    private static final int PAGE_SIZE = 100;
    private static final int MAX_PAGES = 10;

    private final ShopeeShopApiExecutor executor;

    public record ShopeeDiscountSummary(
            long discountId,
            String discountName,
            long startTime,
            long endTime,
            String status,
            int source,
            List<Long> itemIds
    ) {
        public boolean isLivestream() {
            return source == SOURCE_LIVESTREAM;
        }
    }

    public List<ShopeeDiscountSummary> listDiscounts(Long connectionId, String status) {
        String statusParam = (status == null || status.isBlank()) ? "all" : status.trim().toLowerCase();
        List<ShopeeDiscountSummary> result = new ArrayList<>();
        for (int page = 1; page <= MAX_PAGES; page++) {
            Map<String, String> query = new LinkedHashMap<>();
            query.put("discount_status", statusParam);
            query.put("page_no", String.valueOf(page));
            query.put("page_size", String.valueOf(PAGE_SIZE));
            JsonNode data = executor.call(connectionId, "GET", "/api/v2/discount/get_discount_list", query, null);
            JsonNode list = data.path("discount_list");
            if (list.isArray()) {
                for (JsonNode d : list) {
                    result.add(new ShopeeDiscountSummary(
                            d.path("discount_id").asLong(),
                            d.path("discount_name").asText(""),
                            d.path("start_time").asLong(0L),
                            d.path("end_time").asLong(0L),
                            d.path("status").asText(""),
                            d.path("source").asInt(0),
                            List.of()
                    ));
                }
            }
            if (!data.path("more").asBoolean(false)) {
                break;
            }
        }
        return result;
    }

    public ShopeeDiscountSummary getDiscount(Long connectionId, long discountId) {
        Map<String, String> query = new LinkedHashMap<>();
        query.put("discount_id", String.valueOf(discountId));
        query.put("page_no", "1");
        query.put("page_size", "100");
        JsonNode data = executor.call(connectionId, "GET", "/api/v2/discount/get_discount", query, null);
        List<Long> itemIds = new ArrayList<>();
        JsonNode items = data.path("item_list");
        if (items.isArray()) {
            for (JsonNode item : items) {
                long id = item.path("item_id").asLong(0L);
                if (id > 0) {
                    itemIds.add(id);
                }
            }
        }
        return new ShopeeDiscountSummary(
                data.path("discount_id").asLong(discountId),
                data.path("discount_name").asText(""),
                data.path("start_time").asLong(0L),
                data.path("end_time").asLong(0L),
                data.path("status").asText(""),
                data.path("source").asInt(0),
                itemIds
        );
    }
}
