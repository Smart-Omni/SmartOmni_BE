package com.smartomni.integration.client.shopee;

import com.fasterxml.jackson.databind.JsonNode;
import com.smartomni.integration.dto.shopee.ShopeeAccountHealthDto;
import com.smartomni.integration.dto.shopee.ShopeeAccountHealthDto.LateOrderRecord;
import com.smartomni.integration.dto.shopee.ShopeeAccountHealthDto.MetricItem;
import com.smartomni.integration.dto.shopee.ShopeeAccountHealthDto.PenaltyRecord;
import com.smartomni.integration.dto.shopee.ShopeeAccountHealthDto.PunishmentRecord;
import com.smartomni.integration.service.shopee.ShopeeShopApiExecutor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Client for Shopee Open API v2 AccountHealth endpoints.
 * Strictly returns UNAVAILABLE when Shopee data cannot be retrieved — never falls back to internal SQL estimates.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ShopeeAccountHealthClient {

    private final ShopeeShopApiExecutor executor;

    public ShopeeAccountHealthDto fetchSnapshot(Long connectionId) {
        try {
            JsonNode perf = executor.call(connectionId, "GET", "/api/v2/account_health/get_shop_performance", Map.of(), null);
            JsonNode overall = perf.path("overall_performance");

            List<MetricItem> metrics = new ArrayList<>();
            JsonNode metricArr = perf.path("metric_list");
            if (metricArr.isArray()) {
                for (JsonNode m : metricArr) {
                    long metricId = m.path("metric_id").asLong();
                    Integer affectedCount = null;
                    if (metricId == 1L || metricId == 3L) {
                        affectedCount = fetchMetricAffectedCount(connectionId, metricId);
                    }
                    JsonNode target = m.path("target");
                    metrics.add(new MetricItem(
                            metricId,
                            m.path("metric_type").asInt(),
                            m.path("metric_name").asText(""),
                            decimalOrNull(m.path("current_period")),
                            decimalOrNull(m.path("last_period")),
                            m.path("unit").asInt(1),
                            decimalOrNull(target.path("value")),
                            target.path("comparator").asText("<"),
                            affectedCount
                    ));
                }
            }

            List<PenaltyRecord> penalties = new ArrayList<>();
            int totalPenaltyPoints = 0;
            JsonNode penNode = executor.call(connectionId, "GET", "/api/v2/account_health/get_penalty_point_history",
                    Map.of("page_no", "1", "page_size", "50"), null);
            JsonNode penArr = penNode.path("penalty_point_list");
            if (penArr.isArray()) {
                for (JsonNode p : penArr) {
                    int latest = p.path("latest_point_num").asInt(0);
                    totalPenaltyPoints += latest;
                    penalties.add(new PenaltyRecord(
                            p.path("reference_id").asLong(),
                            p.path("violation_type").asInt(),
                            p.path("original_point_num").asInt(0),
                            latest,
                            p.path("issue_time").asLong()
                    ));
                }
            }

            List<PunishmentRecord> punishments = new ArrayList<>();
            Map<String, String> punQuery = new LinkedHashMap<>();
            punQuery.put("punishment_status", "1");
            punQuery.put("page_no", "1");
            punQuery.put("page_size", "50");
            JsonNode punNode = executor.call(connectionId, "GET", "/api/v2/account_health/get_punishment_history", punQuery, null);
            JsonNode punArr = punNode.path("punishment_list");
            if (punArr.isArray()) {
                for (JsonNode pun : punArr) {
                    punishments.add(new PunishmentRecord(
                            pun.path("reference_id").asLong(),
                            pun.path("punishment_type").asInt(),
                            pun.path("reason").asInt(),
                            pun.path("issue_time").asLong(),
                            pun.path("start_time").asLong(),
                            pun.path("end_time").asLong(),
                            pun.hasNonNull("listing_limit") ? pun.path("listing_limit").asInt() : null,
                            pun.hasNonNull("order_limit") ? pun.path("order_limit").asText() : null
                    ));
                }
            }

            List<LateOrderRecord> lateOrders = new ArrayList<>();
            JsonNode lateNode = executor.call(connectionId, "GET", "/api/v2/account_health/get_late_orders",
                    Map.of("page_no", "1", "page_size", "50"), null);
            int totalLateOrders = lateNode.path("total_count").asInt(0);
            JsonNode lateArr = lateNode.path("late_order_list");
            if (lateArr.isArray()) {
                for (JsonNode lo : lateArr) {
                    lateOrders.add(new LateOrderRecord(
                            lo.path("order_sn").asText(""),
                            lo.path("shipping_deadline").asLong(),
                            lo.path("late_by_days").asInt(0)
                    ));
                }
            }

            return new ShopeeAccountHealthDto(
                    "AVAILABLE",
                    null,
                    overall.hasNonNull("rating") ? overall.path("rating").asInt() : null,
                    overall.hasNonNull("fulfillment_failed") ? overall.path("fulfillment_failed").asInt() : null,
                    overall.hasNonNull("listing_failed") ? overall.path("listing_failed").asInt() : null,
                    overall.hasNonNull("custom_service_failed") ? overall.path("custom_service_failed").asInt() : null,
                    metrics,
                    penalties,
                    totalPenaltyPoints,
                    punishments,
                    lateOrders,
                    totalLateOrders
            );
        } catch (Exception ex) {
            log.warn("Failed to fetch Shopee AccountHealth for connectionId={}: {}", connectionId, ex.getMessage());
            return ShopeeAccountHealthDto.unavailable("Không thể lấy dữ liệu AccountHealth từ Shopee: " + ex.getMessage());
        }
    }

    private Integer fetchMetricAffectedCount(Long connectionId, long metricId) {
        try {
            Map<String, String> query = new LinkedHashMap<>();
            query.put("metric_id", String.valueOf(metricId));
            query.put("page_no", "1");
            query.put("page_size", "1");
            JsonNode res = executor.call(connectionId, "GET", "/api/v2/account_health/get_metric_source_detail", query, null);
            return res.hasNonNull("total_count") ? res.path("total_count").asInt() : null;
        } catch (Exception ex) {
            log.debug("Could not fetch metric_source_detail for metricId={}: {}", metricId, ex.getMessage());
            return null;
        }
    }

    private static BigDecimal decimalOrNull(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        if (node.isNumber()) {
            return node.decimalValue();
        }
        String text = node.asText("").trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            return new BigDecimal(text);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
