package com.smartomni.integration.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * Aggregated Shopee product engagement metrics and recent buyer comments
 * served internally to {@code smartomni-service-ai} for conversion & review defect diagnostics.
 */
public record MarketplaceEngagementDto(
        List<ProductMetricItem> items,
        List<ReviewCommentItem> recentComments
) {
    public record ProductMetricItem(
            long itemId,
            long views,
            long likes,
            long sale,
            BigDecimal ratingStar,
            int commentCount
    ) {}

    public record ReviewCommentItem(
            long commentId,
            long itemId,
            String orderSn,
            int ratingStar,
            String comment,
            long createTime
    ) {}
}
