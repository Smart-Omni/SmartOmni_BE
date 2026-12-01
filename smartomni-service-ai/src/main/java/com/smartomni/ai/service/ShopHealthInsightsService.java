package com.smartomni.ai.service;

import com.smartomni.ai.client.ShopeeAccountHealthInternalClient;
import com.smartomni.ai.client.ShopeeAccountHealthInternalClient.MetricItem;
import com.smartomni.ai.client.ShopeeAccountHealthInternalClient.Snapshot;
import com.smartomni.ai.dto.insights.OrderOutcomesResponse;
import com.smartomni.ai.dto.insights.OrderOutcomesResponse.AftersalesBlock;
import com.smartomni.ai.dto.insights.OrderOutcomesResponse.ReasonBreakdownRow;
import com.smartomni.ai.dto.insights.OrderOutcomesResponse.SummaryBlock;
import com.smartomni.ai.dto.insights.ShopHealthInsightsResponse;
import com.smartomni.ai.dto.insights.ShopHealthInsightsResponse.PenaltyEvent;
import com.smartomni.ai.dto.insights.ShopHealthInsightsResponse.PunishmentSummary;
import com.smartomni.ai.dto.insights.ShopHealthInsightsResponse.RateMetric;
import com.smartomni.ai.dto.insights.ShopHealthInsightsResponse.ShopeeHealthBlock;
import com.smartomni.ai.dto.insights.ShopHealthInsightsResponse.TiktokHealthBlock;
import com.smartomni.common.exception.BusinessException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Deterministic SQL & Shopee AccountHealth aggregation for "Sức khỏe Shop" and "Hủy & Hoàn" (GMT+7).
 */
@Service
public class ShopHealthInsightsService {

    static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter SHORT_DAY_FMT = DateTimeFormatter.ofPattern("dd/MM");
    private static final DateTimeFormatter FULL_DAY_FMT = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final List<String> CANCEL_CATEGORIES = List.of(
            "Người mua đổi ý",
            "Shop hết hàng",
            "Không liên hệ được người mua",
            "Vận chuyển / nền tảng hủy",
            "Khác / chưa xác định"
    );
    private static final List<String> RETURN_CATEGORIES = List.of(
            "Sản phẩm lỗi / hư hỏng",
            "Không đúng mô tả",
            "Giao sai / thiếu sản phẩm",
            "Người mua đổi ý / khác"
    );

    private final NamedParameterJdbcTemplate jdbc;
    private final ShopeeAccountHealthInternalClient shopeeHealthClient;
    private final Clock clock;

    @Autowired
    public ShopHealthInsightsService(
            NamedParameterJdbcTemplate jdbc,
            ShopeeAccountHealthInternalClient shopeeHealthClient) {
        this(jdbc, shopeeHealthClient, Clock.systemUTC());
    }

    ShopHealthInsightsService(
            NamedParameterJdbcTemplate jdbc,
            ShopeeAccountHealthInternalClient shopeeHealthClient,
            Clock clock) {
        this.jdbc = jdbc;
        this.shopeeHealthClient = shopeeHealthClient;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public ShopHealthInsightsResponse getShopHealth(Long tenantId) {
        requireTenant(tenantId);
        Instant now = clock.instant();
        LocalDate today = now.atZone(VN_ZONE).toLocalDate();

        Map<String, Boolean> activeConnections = loadActiveConnections(tenantId);
        boolean shopeeConnected = activeConnections.getOrDefault("shopee", false);
        boolean tiktokConnected = activeConnections.getOrDefault("tiktok_shop", false);

        int shopeeDueSoon = countDueSoon(tenantId, "shopee", now);
        int tiktokDueSoon = countDueSoon(tenantId, "tiktok_shop", now);

        ShopeeHealthBlock shopeeBlock = buildShopeeBlock(tenantId, shopeeConnected, shopeeDueSoon, today);
        TiktokHealthBlock tiktokBlock = buildTiktokBlock(tenantId, tiktokConnected, tiktokDueSoon, now, today);

        return new ShopHealthInsightsResponse(
                now,
                "GMT+7",
                shopeeDueSoon + tiktokDueSoon,
                shopeeBlock,
                tiktokBlock
        );
    }

    @Transactional(readOnly = true)
    public OrderOutcomesResponse getOrderOutcomes(Long tenantId, int periodDays) {
        requireTenant(tenantId);
        if (periodDays != 7 && periodDays != 30) {
            throw new BusinessException("periodDays must be 7 or 30", HttpStatus.BAD_REQUEST, "INVALID_PERIOD");
        }

        Instant now = clock.instant();
        LocalDate endDate = now.atZone(VN_ZONE).toLocalDate();
        LocalDate startDate = endDate.minusDays(periodDays - 1L);
        Instant from = startDate.atStartOfDay(VN_ZONE).toInstant();
        Instant to = endDate.plusDays(1L).atStartOfDay(VN_ZONE).toInstant();
        String periodLabel = startDate.format(FULL_DAY_FMT) + " – " + endDate.format(FULL_DAY_FMT);

        List<LocalDate> dateBuckets = new ArrayList<>(periodDays);
        List<String> dateLabels = new ArrayList<>(periodDays);
        for (int i = 0; i < periodDays; i++) {
            LocalDate d = startDate.plusDays(i);
            dateBuckets.add(d);
            dateLabels.add(periodDays == 7 ? String.valueOf(d.getDayOfMonth()) : d.format(SHORT_DAY_FMT));
        }

        long totalPlacedOrders = countPlacedOrders(tenantId, from, to);
        long totalCompletedOrders = countCompletedOrders(tenantId, from, to);

        List<CancelRow> cancelRows = loadCancelledOrders(tenantId, from, to);
        List<ReturnRow> returnRows = loadReturns(tenantId, from, to);

        Map<String, long[]> cancelByReason = initBuckets(CANCEL_CATEGORIES);
        Map<LocalDate, long[]> cancelSeries = initDateSeries(dateBuckets);
        long shopeeCancels = 0;
        long tiktokCancels = 0;

        for (CancelRow row : cancelRows) {
            boolean isShopee = "shopee".equals(row.platform());
            if (isShopee) shopeeCancels++;
            else tiktokCancels++;

            String cat = classifyCancelReason(row.cancelBy(), row.cancelReason());
            cancelByReason.get(cat)[isShopee ? 0 : 1]++;

            LocalDate day = row.cancelledAt().atZone(VN_ZONE).toLocalDate();
            long[] bucket = cancelSeries.get(day);
            if (bucket != null) bucket[isShopee ? 0 : 1]++;
        }

        Map<String, long[]> returnByReason = initBuckets(RETURN_CATEGORIES);
        Map<LocalDate, long[]> returnSeries = initDateSeries(dateBuckets);
        long shopeeReturns = 0;
        long tiktokReturns = 0;
        BigDecimal totalRefunds = BigDecimal.ZERO;

        for (ReturnRow row : returnRows) {
            boolean isShopee = "shopee".equals(row.platform());
            if (isShopee) shopeeReturns++;
            else tiktokReturns++;

            if (row.refundAmount() != null && isConfirmedRefundStatus(row.status())) {
                totalRefunds = totalRefunds.add(row.refundAmount());
            }

            String cat = classifyReturnReason(row.reason());
            returnByReason.get(cat)[isShopee ? 0 : 1]++;

            LocalDate day = row.createdAt().atZone(VN_ZONE).toLocalDate();
            long[] bucket = returnSeries.get(day);
            if (bucket != null) bucket[isShopee ? 0 : 1]++;
        }

        List<ReasonBreakdownRow> cancelReasonRows = toBreakdownRows(cancelByReason);
        List<ReasonBreakdownRow> returnReasonRows = toBreakdownRows(returnByReason);

        long totalCancels = shopeeCancels + tiktokCancels;
        long totalReturns = shopeeReturns + tiktokReturns;

        return new OrderOutcomesResponse(
                periodDays,
                periodLabel,
                "GMT+7",
                from,
                to,
                new SummaryBlock(
                        totalCancels,
                        pct(totalCancels, totalPlacedOrders),
                        shopeeCancels,
                        tiktokCancels,
                        topReason(cancelReasonRows),
                        dateBuckets.stream().map(d -> cancelSeries.get(d)[0]).toList(),
                        dateBuckets.stream().map(d -> cancelSeries.get(d)[1]).toList()
                ),
                new AftersalesBlock(
                        totalReturns,
                        pct(totalReturns, totalCompletedOrders),
                        shopeeReturns,
                        tiktokReturns,
                        totalRefunds,
                        topReason(returnReasonRows),
                        dateBuckets.stream().map(d -> returnSeries.get(d)[0]).toList(),
                        dateBuckets.stream().map(d -> returnSeries.get(d)[1]).toList()
                ),
                cancelReasonRows,
                returnReasonRows,
                dateLabels
        );
    }

    private ShopeeHealthBlock buildShopeeBlock(Long tenantId, boolean connected, int dueSoon, LocalDate today) {
        int quarter = ((today.getMonthValue() - 1) / 3) + 1;
        String quarterLabel = "Quý " + quarter + "/" + today.getYear();
        LocalDate prevMonday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(1);
        LocalDate prevSunday = prevMonday.plusDays(6);
        String weekLabel = "Tuần " + prevMonday.format(SHORT_DAY_FMT) + "–" + prevSunday.format(SHORT_DAY_FMT) + ", " + prevSunday.getYear();

        if (!connected) {
            return new ShopeeHealthBlock(
                    "UNAVAILABLE",
                    "Chưa kết nối shop Shopee đang hoạt động.",
                    false,
                    quarterLabel,
                    weekLabel,
                    null, null, List.of(), List.of(),
                    new RateMetric("UNAVAILABLE", null, null, BigDecimal.TEN, "<", null),
                    new RateMetric("UNAVAILABLE", null, null, BigDecimal.TEN, "<", null),
                    dueSoon,
                    0
            );
        }

        Snapshot snapshot = shopeeHealthClient.fetchSnapshot(tenantId);
        if (!"AVAILABLE".equals(snapshot.state())) {
            return new ShopeeHealthBlock(
                    "UNAVAILABLE",
                    snapshot.unavailableReason() != null ? snapshot.unavailableReason() : "Không lấy được dữ liệu AccountHealth từ Shopee.",
                    true,
                    quarterLabel,
                    weekLabel,
                    null, null, List.of(), List.of(),
                    new RateMetric("UNAVAILABLE", null, null, BigDecimal.TEN, "<", null),
                    new RateMetric("UNAVAILABLE", null, null, BigDecimal.TEN, "<", null),
                    dueSoon,
                    0
            );
        }

        RateMetric lsr = findMetric(snapshot.metrics(), 1L, BigDecimal.TEN, "<");
        RateMetric nfr = findMetric(snapshot.metrics(), 3L, BigDecimal.TEN, "<");

        List<PenaltyEvent> penaltyEvents = snapshot.penaltyPoints().stream()
                .map(p -> new PenaltyEvent(
                        p.referenceId(),
                        p.violationType(),
                        violationLabel(p.violationType()),
                        p.latestPointNum(),
                        p.issueTime()
                ))
                .toList();

        List<PunishmentSummary> punishments = snapshot.ongoingPunishments().stream()
                .map(p -> new PunishmentSummary(p.referenceId(), p.punishmentType(), p.startTime(), p.endTime()))
                .toList();

        return new ShopeeHealthBlock(
                "AVAILABLE",
                null,
                true,
                quarterLabel,
                weekLabel,
                snapshot.overallRating(),
                snapshot.totalPenaltyPoints(),
                penaltyEvents,
                punishments,
                lsr,
                nfr,
                dueSoon,
                snapshot.totalLateOrders()
        );
    }

    private TiktokHealthBlock buildTiktokBlock(Long tenantId, boolean connected, int dueSoon, Instant now, LocalDate today) {
        LocalDate start = today.minusDays(6);
        String windowLabel = "7 ngày · " + start.format(SHORT_DAY_FMT) + "–" + today.format(SHORT_DAY_FMT) + "/" + today.getYear();
        if (!connected) {
            return new TiktokHealthBlock(
                    "UNAVAILABLE",
                    "Chưa kết nối TikTok Shop đang hoạt động.",
                    false,
                    windowLabel,
                    0L, null, 0L,
                    "UNAVAILABLE", null, 0L,
                    "UNAVAILABLE", null, 0L,
                    dueSoon
            );
        }

        Instant from = start.atStartOfDay(VN_ZONE).toInstant();
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("tenantId", tenantId)
                .addValue("fromTs", Timestamp.from(from))
                .addValue("nowTs", Timestamp.from(now));

        Map<String, Object> row = jdbc.queryForMap("""
                SELECT
                    COUNT(*) FILTER (WHERE status <> 'pending') AS checked_orders,
                    COUNT(*) FILTER (
                        WHERE sla_deadline IS NOT NULL
                          AND (
                              (platform_rts_at IS NOT NULL AND platform_rts_at > sla_deadline)
                              OR (status = 'to_ship' AND sla_deadline < :nowTs)
                          )
                    ) AS late_dispatch_count,
                    COUNT(*) FILTER (WHERE status = 'cancelled' AND cancel_by IS NOT NULL) AS cancels_with_initiator,
                    COUNT(*) FILTER (WHERE status = 'cancelled' AND cancel_by IN ('SELLER', 'SYSTEM')) AS sfcr_orders,
                    COUNT(*) FILTER (WHERE platform_collection_due_at IS NOT NULL) AS collection_sla_checked,
                    COUNT(*) FILTER (
                        WHERE platform_collection_due_at IS NOT NULL
                          AND platform_collected_at IS NOT NULL
                          AND platform_collected_at > platform_collection_due_at
                    ) AS late_collection_count
                FROM orders
                WHERE tenant_id = :tenantId
                  AND platform = 'tiktok_shop'
                  AND COALESCE(marketplace_created_at, created_at) >= :fromTs
                """, params);

        long checked = ((Number) row.get("checked_orders")).longValue();
        long lateDispatch = ((Number) row.get("late_dispatch_count")).longValue();
        long cancelsWithInit = ((Number) row.get("cancels_with_initiator")).longValue();
        long sfcrOrders = ((Number) row.get("sfcr_orders")).longValue();
        long collectionChecked = ((Number) row.get("collection_sla_checked")).longValue();
        long lateCollection = ((Number) row.get("late_collection_count")).longValue();

        BigDecimal estimatedLdr = checked > 0 ? pct(lateDispatch, checked) : BigDecimal.ZERO;
        String sfcrState = (checked == 0 || cancelsWithInit > 0) ? "ESTIMATED" : "UNAVAILABLE";
        BigDecimal estimatedSfcr = "ESTIMATED".equals(sfcrState) ? (checked > 0 ? pct(sfcrOrders, checked) : BigDecimal.ZERO) : null;

        String collectionState = collectionChecked > 0 ? "ESTIMATED" : "UNAVAILABLE";
        BigDecimal collectionRate = collectionChecked > 0 ? pct(lateCollection, collectionChecked) : null;

        return new TiktokHealthBlock(
                "ESTIMATED",
                null,
                true,
                windowLabel,
                checked,
                estimatedLdr,
                lateDispatch,
                sfcrState,
                estimatedSfcr,
                sfcrOrders,
                collectionState,
                collectionRate,
                lateCollection,
                dueSoon
        );
    }

    private int countDueSoon(Long tenantId, String platform, Instant now) {
        Instant horizon = now.plusSeconds(24 * 3600L);
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM orders
                WHERE tenant_id = :tenantId
                  AND platform = CAST(:platform AS platform_type)
                  AND status = 'to_ship'
                  AND sla_deadline IS NOT NULL
                  AND sla_deadline <= :horizon
                """,
                new MapSqlParameterSource()
                        .addValue("tenantId", tenantId)
                        .addValue("platform", platform)
                        .addValue("horizon", Timestamp.from(horizon)),
                Integer.class);
        return count != null ? count : 0;
    }

    private Map<String, Boolean> loadActiveConnections(Long tenantId) {
        Map<String, Boolean> result = new LinkedHashMap<>();
        jdbc.query("""
                SELECT platform::text AS platform,
                       BOOL_OR(status = 'connected') AS active
                FROM marketplace_connections
                WHERE tenant_id = :tenantId
                GROUP BY platform
                """,
                new MapSqlParameterSource("tenantId", tenantId),
                rs -> {
                    result.put(rs.getString("platform"), rs.getBoolean("active"));
                });
        return result;
    }

    private long countPlacedOrders(Long tenantId, Instant from, Instant to) {
        Long count = jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM orders
                WHERE tenant_id = :tenantId
                  AND COALESCE(marketplace_created_at, created_at) >= :fromTs
                  AND COALESCE(marketplace_created_at, created_at) < :toTs
                """,
                new MapSqlParameterSource()
                        .addValue("tenantId", tenantId)
                        .addValue("fromTs", Timestamp.from(from))
                        .addValue("toTs", Timestamp.from(to)),
                Long.class);
        return count != null ? count : 0L;
    }

    private long countCompletedOrders(Long tenantId, Instant from, Instant to) {
        Long count = jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM orders
                WHERE tenant_id = :tenantId
                  AND status = 'completed'
                  AND COALESCE(completed_at, updated_at) >= :fromTs
                  AND COALESCE(completed_at, updated_at) < :toTs
                """,
                new MapSqlParameterSource()
                        .addValue("tenantId", tenantId)
                        .addValue("fromTs", Timestamp.from(from))
                        .addValue("toTs", Timestamp.from(to)),
                Long.class);
        return count != null ? count : 0L;
    }

    private List<CancelRow> loadCancelledOrders(Long tenantId, Instant from, Instant to) {
        return jdbc.query("""
                SELECT platform::text AS platform,
                       cancel_by,
                       cancel_reason,
                       COALESCE(marketplace_cancelled_at, platform_cancelled_at, updated_at) AS cancelled_at
                FROM orders
                WHERE tenant_id = :tenantId
                  AND status = 'cancelled'
                  AND COALESCE(marketplace_cancelled_at, platform_cancelled_at, updated_at) >= :fromTs
                  AND COALESCE(marketplace_cancelled_at, platform_cancelled_at, updated_at) < :toTs
                """,
                new MapSqlParameterSource()
                        .addValue("tenantId", tenantId)
                        .addValue("fromTs", Timestamp.from(from))
                        .addValue("toTs", Timestamp.from(to)),
                (rs, rowNum) -> new CancelRow(
                        rs.getString("platform"),
                        rs.getString("cancel_by"),
                        rs.getString("cancel_reason"),
                        rs.getTimestamp("cancelled_at").toInstant()
                ));
    }

    private List<ReturnRow> loadReturns(Long tenantId, Instant from, Instant to) {
        return jdbc.query("""
                SELECT platform::text AS platform,
                       reason,
                       status::text AS status,
                       refund_amount,
                       COALESCE(marketplace_created_at, created_at) AS created_at
                FROM returns_refunds
                WHERE tenant_id = :tenantId
                  AND COALESCE(marketplace_created_at, created_at) >= :fromTs
                  AND COALESCE(marketplace_created_at, created_at) < :toTs
                """,
                new MapSqlParameterSource()
                        .addValue("tenantId", tenantId)
                        .addValue("fromTs", Timestamp.from(from))
                        .addValue("toTs", Timestamp.from(to)),
                (rs, rowNum) -> new ReturnRow(
                        rs.getString("platform"),
                        rs.getString("reason"),
                        rs.getString("status"),
                        rs.getBigDecimal("refund_amount"),
                        rs.getTimestamp("created_at").toInstant()
                ));
    }

    static String classifyCancelReason(String cancelBy, String cancelReason) {
        String r = cancelReason == null ? "" : cancelReason.trim().toUpperCase(Locale.ROOT);
        String by = cancelBy == null ? "" : cancelBy.trim().toUpperCase(Locale.ROOT);

        if (r.contains("OUT_OF_STOCK") || r.contains("PRICING") || r.contains("SELLER")) {
            return "Shop hết hàng";
        }
        if (r.contains("UNABLE_TO_CONTACT") || r.contains("BUYER_UNREACHABLE") || r.contains("NO_RESPONSE")) {
            return "Không liên hệ được người mua";
        }
        if (r.contains("LOGISTIC") || r.contains("PICKUP") || r.contains("UNDELIVERABLE") || r.contains("BACKEND") || "SYSTEM".equals(by)) {
            return "Vận chuyển / nền tảng hủy";
        }
        if (r.contains("CHANGE_MIND") || r.contains("CHANGED_MIND") || r.contains("BUYER") || "BUYER".equals(by)) {
            return "Người mua đổi ý";
        }
        return "Khác / chưa xác định";
    }

    static String classifyReturnReason(String reason) {
        String r = reason == null ? "" : reason.trim().toUpperCase(Locale.ROOT);
        if (r.contains("DAMAG") || r.contains("DEFECT") || r.contains("DMG") || r.contains("BROKEN")) {
            return "Sản phẩm lỗi / hư hỏng";
        }
        if (r.contains("DESCRIPT") || r.contains("DESCRIB") || r.contains("DIFFERENT") || r.contains("COUNTERFEIT") || r.contains("FAKE")) {
            return "Không đúng mô tả";
        }
        if (r.contains("WRONG") || r.contains("MISSING") || r.contains("INCOMPLETE") || r.contains("NOT_RECEIPT")) {
            return "Giao sai / thiếu sản phẩm";
        }
        return "Người mua đổi ý / khác";
    }

    private static boolean isConfirmedRefundStatus(String status) {
        if (status == null) return false;
        String s = status.toUpperCase(Locale.ROOT);
        return "APPROVED".equals(s) || "COMPLETED".equals(s);
    }

    private static RateMetric findMetric(List<MetricItem> items, long metricId, BigDecimal defaultTarget, String defaultComp) {
        return items.stream()
                .filter(m -> m.metricId() == metricId)
                .findFirst()
                .map(m -> new RateMetric(
                        m.currentPeriod() != null ? "AVAILABLE" : "UNAVAILABLE",
                        m.currentPeriod(),
                        m.lastPeriod(),
                        m.targetValue() != null ? m.targetValue() : defaultTarget,
                        m.targetComparator() != null ? m.targetComparator() : defaultComp,
                        m.affectedCount()
                ))
                .orElseGet(() -> new RateMetric("UNAVAILABLE", null, null, defaultTarget, defaultComp, null));
    }

    private static String violationLabel(int violationType) {
        return switch (violationType) {
            case 5, 8, 3070 -> "Giao hàng trễ (LSR)";
            case 6, 7, 3060, 3068 -> "Đơn không hoàn tất (NFR)";
            case 9, 3090, 3091, 3092, 3093 -> "Sản phẩm cấm";
            case 10, 14, 15, 3094, 3095, 3096, 3097 -> "Hàng giả / bản quyền";
            case 11, 3098, 3099, 3100, 3101 -> "Spam đăng bán";
            case 16 -> "Tỷ lệ đặt trước (POL)";
            case 21 -> "Tỷ lệ phản hồi chat";
            default -> "Vi phạm #" + violationType;
        };
    }

    private static Map<String, long[]> initBuckets(List<String> keys) {
        Map<String, long[]> map = new LinkedHashMap<>();
        for (String key : keys) {
            map.put(key, new long[2]);
        }
        return map;
    }

    private static Map<LocalDate, long[]> initDateSeries(List<LocalDate> dates) {
        Map<LocalDate, long[]> map = new LinkedHashMap<>();
        for (LocalDate d : dates) {
            map.put(d, new long[2]);
        }
        return map;
    }

    private static List<ReasonBreakdownRow> toBreakdownRows(Map<String, long[]> map) {
        List<ReasonBreakdownRow> rows = new ArrayList<>(map.size());
        for (Map.Entry<String, long[]> e : map.entrySet()) {
            rows.add(new ReasonBreakdownRow(e.getKey(), e.getValue()[0], e.getValue()[1]));
        }
        return rows;
    }

    private static String topReason(List<ReasonBreakdownRow> rows) {
        ReasonBreakdownRow best = null;
        long bestSum = 0;
        for (ReasonBreakdownRow row : rows) {
            long sum = row.shopee() + row.tiktok();
            if (sum > bestSum) {
                bestSum = sum;
                best = row;
            }
        }
        return best != null ? best.label() : "Chưa có dữ liệu";
    }

    private static BigDecimal pct(long numerator, long denominator) {
        if (denominator <= 0 || numerator <= 0) {
            return BigDecimal.ZERO.setScale(1, RoundingMode.HALF_UP);
        }
        return BigDecimal.valueOf(numerator * 100.0 / denominator).setScale(1, RoundingMode.HALF_UP);
    }

    private static void requireTenant(Long tenantId) {
        if (tenantId == null || tenantId <= 0) {
            throw new BusinessException("tenantId is required", HttpStatus.BAD_REQUEST, "TENANT_REQUIRED");
        }
    }

    private record CancelRow(String platform, String cancelBy, String cancelReason, Instant cancelledAt) {}
    private record ReturnRow(String platform, String reason, String status, BigDecimal refundAmount, Instant createdAt) {}
}
