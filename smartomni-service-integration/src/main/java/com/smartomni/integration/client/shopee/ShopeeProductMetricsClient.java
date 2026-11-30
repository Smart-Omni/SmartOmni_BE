package com.smartomni.integration.client.shopee;

import com.fasterxml.jackson.databind.JsonNode;
import com.smartomni.integration.service.shopee.ShopeeShopApiExecutor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Read-only client for Shopee product engagement & review endpoints
 * ({@code get_item_extra_info} and {@code get_comment}).
 */
@Component
@RequiredArgsConstructor
public class ShopeeProductMetricsClient {

    private static final int MAX_BATCH = 50;

    private final ShopeeShopApiExecutor executor;

    public record ItemExtraMetric(
            long itemId,
            long sale,
            long views,
            long likes,
            BigDecimal ratingStar,
            int commentCount
    ) {}

    public record BuyerComment(
            long commentId,
            String orderSn,
            long itemId,
            long modelId,
            String buyerUsername,
            int ratingStar,
            String comment,
            long createTime
    ) {}

    public List<ItemExtraMetric> getItemExtraInfo(Long connectionId, List<Long> itemIds) {
        if (itemIds == null || itemIds.isEmpty()) {
            return List.of();
        }
        List<Long> batch = itemIds.stream().distinct().limit(MAX_BATCH).toList();
        String joined = batch.stream().map(String::valueOf).collect(Collectors.joining(","));
        Map<String, String> query = new LinkedHashMap<>();
        query.put("item_id_list", joined);

        JsonNode data = executor.call(connectionId, "GET", "/api/v2/product/get_item_extra_info", query, null);
        List<ItemExtraMetric> out = new ArrayList<>();
        JsonNode list = data.path("item_list");
        if (list.isArray()) {
            for (JsonNode n : list) {
                BigDecimal rating = n.hasNonNull("rating_star")
                        ? BigDecimal.valueOf(n.path("rating_star").asDouble())
                        : null;
                out.add(new ItemExtraMetric(
                        n.path("item_id").asLong(),
                        n.path("sale").asLong(0L),
                        n.path("views").asLong(0L),
                        n.path("likes").asLong(0L),
                        rating,
                        n.path("comment_count").asInt(0)
                ));
            }
        }
        return out;
    }

    public List<BuyerComment> getRecentComments(Long connectionId, int pageSize) {
        int clamped = Math.min(100, Math.max(1, pageSize));
        Map<String, String> query = new LinkedHashMap<>();
        query.put("page_size", String.valueOf(clamped));
        query.put("cursor", "0");

        JsonNode data = executor.call(connectionId, "GET", "/api/v2/product/get_comment", query, null);
        List<BuyerComment> out = new ArrayList<>();
        JsonNode list = data.path("item_comment_list");
        if (list.isArray()) {
            for (JsonNode c : list) {
                out.add(new BuyerComment(
                        c.path("comment_id").asLong(),
                        c.path("order_sn").asText(""),
                        c.path("item_id").asLong(0L),
                        c.path("model_id").asLong(0L),
                        c.path("buyer_username").asText(""),
                        c.path("rating_star").asInt(0),
                        c.path("comment").asText(""),
                        c.path("create_time").asLong(0L)
                ));
            }
        }
        return out;
    }
}
