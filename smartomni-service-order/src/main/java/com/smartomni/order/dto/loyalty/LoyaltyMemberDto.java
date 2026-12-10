package com.smartomni.order.dto.loyalty;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * A shop's view of one customer. {@code email} and {@code phone} are already masked when {@code contactConsent} is
 * false. {@code phone} is self-declared; only the email can be verified.
 */
public record LoyaltyMemberDto(
        Long customerId,
        String memberCode,
        String fullName,
        String email,
        String phone,
        boolean emailVerified,
        boolean contactConsent,
        Instant joinedAt,
        long totalPoints,
        String tier,
        long claimedOrders,
        BigDecimal totalSpent,
        Instant lastClaimedAt) {

    public record Page(List<LoyaltyMemberDto> content, int page, int size, long totalElements, int totalPages,
                       Summary summary) {
    }

    /** Whole-shop counts, independent of the search. */
    public record Summary(long members, long earned, long consented) {
    }

    public record Detail(LoyaltyMemberDto customer, List<ClaimedOrder> orders, List<PlatformSpend> spendByPlatform,
                         List<LoyaltyRewardRequestDto> vouchers) {
    }

    public record ClaimedOrder(Long orderId, String platform, String platformOrderId, BigDecimal amount, long points,
                               Instant claimedAt) {
    }

    public record PlatformSpend(String platform, long orders, BigDecimal amount) {
    }
}
