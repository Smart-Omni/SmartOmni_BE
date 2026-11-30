package com.smartomni.integration.controller;

import com.smartomni.common.dto.ApiResponse;
import com.smartomni.common.tenant.TenantContext;
import com.smartomni.integration.client.shopee.ShopeeDiscountClient;
import com.smartomni.integration.client.shopee.ShopeeProductMetricsClient;
import com.smartomni.integration.client.shopee.ShopeeVoucherClient;
import com.smartomni.integration.client.tiktok.TiktokVoucherClient;
import com.smartomni.integration.dto.MarketplaceEngagementDto;
import com.smartomni.integration.dto.MarketplaceEngagementDto.ProductMetricItem;
import com.smartomni.integration.dto.MarketplaceEngagementDto.ReviewCommentItem;
import com.smartomni.integration.dto.MarketplacePromotionsDto;
import com.smartomni.integration.dto.MarketplacePromotionsDto.LivePromotionItem;
import com.smartomni.integration.dto.tiktok.TiktokVoucherDto;
import com.smartomni.integration.entity.MarketplaceConnection;
import com.smartomni.integration.repository.MarketplaceConnectionRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Service-to-service endpoints for {@code smartomni-service-ai} to read live marketplace promotions
 * (Shopee discounts/vouchers + TikTok coupons) and Shopee engagement/reviews.
 */
@Slf4j
@RestController
@RequestMapping("/internal/integrations/marketplace")
@RequiredArgsConstructor
public class InternalMarketplacePromotionsController {

    private final MarketplaceConnectionRepository connectionRepository;
    private final ShopeeDiscountClient shopeeDiscountClient;
    private final ShopeeVoucherClient shopeeVoucherClient;
    private final ShopeeProductMetricsClient shopeeProductMetricsClient;
    private final TiktokVoucherClient tiktokVoucherClient;
    private final NamedParameterJdbcTemplate jdbc;

    @GetMapping("/promotions")
    @PreAuthorize("hasRole('INTERNAL_SERVICE')")
    public ApiResponse<MarketplacePromotionsDto> getLivePromotions() {
        Long tenantId = TenantContext.getTenantId();
        List<LivePromotionItem> items = new ArrayList<>();

        // 1. Shopee Discounts & Vouchers
        connectionRepository.findFirstByTenantIdAndPlatformOrderByIdAsc(
                        tenantId, MarketplaceConnection.Platform.SHOPEE)
                .filter(c -> c.getStatus() == MarketplaceConnection.ConnectionStatus.CONNECTED)
                .ifPresent(conn -> {
                    try {
                        for (ShopeeDiscountClient.ShopeeDiscountSummary d : shopeeDiscountClient.listDiscounts(conn.getId(), "all")) {
                            if ("expired".equalsIgnoreCase(d.status()) || "deleted".equalsIgnoreCase(d.status())) {
                                continue;
                            }
                            items.add(new LivePromotionItem(
                                    "shopee-discount:" + d.discountId(),
                                    "SHOPEE",
                                    d.isLivestream() ? "LIVESTREAM_DISCOUNT" : "SHOP_DISCOUNT",
                                    d.discountName(),
                                    null,
                                    d.status() != null ? d.status().toUpperCase() : "ONGOING",
                                    epochToInstant(d.startTime()),
                                    epochToInstant(d.endTime()),
                                    null, null, null, null,
                                    d.isLivestream()
                            ));
                        }
                    } catch (Exception ex) {
                        log.debug("Shopee discounts unavailable for tenant={}: {}", tenantId, ex.getMessage());
                    }

                    try {
                        for (ShopeeVoucherClient.ShopeeVoucher v : shopeeVoucherClient.listVouchers(conn.getId(), "all")) {
                            Instant end = epochToInstant(v.endTime());
                            if (end != null && end.isBefore(Instant.now().minusSeconds(86400L * 30))) {
                                continue;
                            }
                            items.add(new LivePromotionItem(
                                    "shopee-voucher:" + v.voucherId(),
                                    "SHOPEE",
                                    "VOUCHER",
                                    v.name(),
                                    v.code(),
                                    "ACTIVE",
                                    epochToInstant(v.startTime()),
                                    end,
                                    v.percentage() != null ? BigDecimal.valueOf(v.percentage()) : null,
                                    v.discountAmount(),
                                    v.usageQuantity(),
                                    v.currentUsage(),
                                    false
                            ));
                        }
                    } catch (Exception ex) {
                        log.debug("Shopee vouchers unavailable for tenant={}: {}", tenantId, ex.getMessage());
                    }
                });

        // 2. TikTok Coupons
        connectionRepository.findFirstByTenantIdAndPlatformOrderByIdAsc(
                        tenantId, MarketplaceConnection.Platform.TIKTOK_SHOP)
                .filter(c -> c.getStatus() == MarketplaceConnection.ConnectionStatus.CONNECTED)
                .ifPresent(conn -> {
                    try {
                        for (TiktokVoucherDto c : tiktokVoucherClient.searchCoupons(conn.getId())) {
                            if ("EXPIRED".equalsIgnoreCase(c.getStatus()) || "DEACTIVATED".equalsIgnoreCase(c.getStatus())) {
                                continue;
                            }
                            BigDecimal pct = "PERCENTAGE_OFF".equalsIgnoreCase(c.getDiscountType()) ? c.getDiscountValue() : null;
                            BigDecimal amt = !"PERCENTAGE_OFF".equalsIgnoreCase(c.getDiscountType()) ? c.getDiscountValue() : null;
                            String extId = c.getTiktokVoucherId() != null ? c.getTiktokVoucherId() : String.valueOf(c.getId());
                            items.add(new LivePromotionItem(
                                    "tiktok-coupon:" + extId,
                                    "TIKTOK_SHOP",
                                    "COUPON",
                                    c.getTitle(),
                                    c.getVoucherCode(),
                                    c.getStatus(),
                                    c.getStartTime(),
                                    c.getEndTime(),
                                    pct,
                                    amt,
                                    c.getUsageLimit(),
                                    c.getRedeemedCount(),
                                    false
                            ));
                        }
                    } catch (Exception ex) {
                        log.debug("TikTok coupons unavailable for tenant={}: {}", tenantId, ex.getMessage());
                    }
                });

        return ApiResponse.success(new MarketplacePromotionsDto(items));
    }

    @GetMapping("/engagement")
    @PreAuthorize("hasRole('INTERNAL_SERVICE')")
    public ApiResponse<MarketplaceEngagementDto> getShopeeEngagement() {
        Long tenantId = TenantContext.getTenantId();
        var connOpt = connectionRepository.findFirstByTenantIdAndPlatformOrderByIdAsc(
                        tenantId, MarketplaceConnection.Platform.SHOPEE)
                .filter(c -> c.getStatus() == MarketplaceConnection.ConnectionStatus.CONNECTED);
        if (connOpt.isEmpty()) {
            return ApiResponse.success(new MarketplaceEngagementDto(List.of(), List.of()));
        }

        Long connectionId = connOpt.get().getId();
        List<ProductMetricItem> metricItems = new ArrayList<>();
        List<ReviewCommentItem> comments = new ArrayList<>();

        try {
            List<Long> itemIds = loadShopeeItemIds(tenantId);
            if (!itemIds.isEmpty()) {
                for (ShopeeProductMetricsClient.ItemExtraMetric m : shopeeProductMetricsClient.getItemExtraInfo(connectionId, itemIds)) {
                    metricItems.add(new ProductMetricItem(
                            m.itemId(), m.views(), m.likes(), m.sale(), m.ratingStar(), m.commentCount()));
                }
            }
        } catch (Exception ex) {
            log.debug("Shopee item extra info unavailable for tenant={}: {}", tenantId, ex.getMessage());
        }

        try {
            for (ShopeeProductMetricsClient.BuyerComment c : shopeeProductMetricsClient.getRecentComments(connectionId, 20)) {
                comments.add(new ReviewCommentItem(
                        c.commentId(), c.itemId(), c.orderSn(), c.ratingStar(), c.comment(), c.createTime()));
            }
        } catch (Exception ex) {
            log.debug("Shopee buyer comments unavailable for tenant={}: {}", tenantId, ex.getMessage());
        }

        return ApiResponse.success(new MarketplaceEngagementDto(metricItems, comments));
    }

    private List<Long> loadShopeeItemIds(Long tenantId) {
        String sql = """
                SELECT DISTINCT external_product_id
                FROM marketplace_product_mappings
                WHERE tenant_id = :tenantId
                  AND LOWER(platform::text) = 'shopee'
                  AND external_product_id IS NOT NULL
                LIMIT 50
                """;
        List<String> rawIds = jdbc.queryForList(sql, new MapSqlParameterSource("tenantId", tenantId), String.class);
        List<Long> out = new ArrayList<>();
        for (String raw : rawIds) {
            try {
                long parsed = Long.parseLong(raw.trim());
                if (parsed > 0) out.add(parsed);
            } catch (Exception ignored) {
                // Skip non-numeric external IDs
            }
        }
        return out;
    }

    private static Instant epochToInstant(long epochSec) {
        return epochSec > 0 ? Instant.ofEpochSecond(epochSec) : null;
    }
}
