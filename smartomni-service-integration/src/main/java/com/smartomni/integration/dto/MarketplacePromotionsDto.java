package com.smartomni.integration.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Aggregated read-only marketplace promotions (Shopee Discounts, Shopee Vouchers, TikTok Coupons)
 * served internally to {@code smartomni-service-ai} for Sales Calendar overlay and AI Advisor context.
 */
public record MarketplacePromotionsDto(
        List<LivePromotionItem> promotions
) {
    public record LivePromotionItem(
            String externalKey,
            String platform,
            String promoType,
            String name,
            String code,
            String status,
            Instant startTime,
            Instant endTime,
            BigDecimal discountPercent,
            BigDecimal discountAmount,
            Integer usageQuantity,
            Integer currentUsage,
            boolean livestream
    ) {}
}
