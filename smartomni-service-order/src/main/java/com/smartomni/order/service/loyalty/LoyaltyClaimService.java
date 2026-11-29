package com.smartomni.order.service.loyalty;

import com.smartomni.common.exception.BusinessException;
import com.smartomni.order.dto.loyalty.ClaimPointsRequest;
import com.smartomni.order.dto.loyalty.LoyaltyClaimDto;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Set;

/**
 * Entry point of a shopper's loyalty claim. NOT transactional on purpose: when the order is missing or not completed
 * locally it asks TikTok Shop for the order (the "missing data" fallback), then waits briefly for the asynchronous
 * ingestion before retrying the transactional claim in {@link LoyaltyCustomerService}.
 *
 * <p>Claims by marketplace order id do not check who bought the order, so unknown ids are rate limited per customer.
 */
@Slf4j
@Service
public class LoyaltyClaimService {

    static final int MAX_UNKNOWN_ORDERS_PER_HOUR = 10;
    static final int SYNC_WAIT_ATTEMPTS = 6;
    static final Duration SYNC_WAIT_STEP = Duration.ofMillis(500);
    private static final Set<String> NOT_SYNCED = Set.of("ORDER_NOT_FOUND", "ORDER_NOT_COMPLETED");

    private final LoyaltyCustomerService customerService;
    private final TiktokOrderRefreshClient refreshClient;
    private final StringRedisTemplate redis;
    private final Sleeper sleeper;

    @Autowired
    public LoyaltyClaimService(LoyaltyCustomerService customerService, TiktokOrderRefreshClient refreshClient,
                               ObjectProvider<StringRedisTemplate> redis) {
        this(customerService, refreshClient, redis.getIfAvailable(), Sleeper.THREAD);
    }

    LoyaltyClaimService(LoyaltyCustomerService customerService, TiktokOrderRefreshClient refreshClient,
                        StringRedisTemplate redis, Sleeper sleeper) {
        this.customerService = customerService;
        this.refreshClient = refreshClient;
        this.redis = redis;
        this.sleeper = sleeper;
    }

    public LoyaltyClaimDto claim(Long customerId, Long tenantId, ClaimPointsRequest request) {
        if (request == null || !request.byPlatformOrderId()) {
            return customerService.claimOrderPoints(customerId, tenantId, request);
        }
        String key = attemptsKey(tenantId, customerId);
        if (unknownAttempts(key) >= MAX_UNKNOWN_ORDERS_PER_HOUR) {
            throw new BusinessException("Too many unknown order ids; try again later",
                    HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_CLAIM_ATTEMPTS");
        }
        try {
            return customerService.claimOrderPoints(customerId, tenantId, request);
        } catch (BusinessException local) {
            if (!NOT_SYNCED.contains(local.getErrorCode())) {
                countUnknown(key, local);
                throw local;
            }
            String platform = LoyaltyCustomerService.normalizePlatform(request.getPlatform());
            String orderId = request.getPlatformOrderId().trim();
            RefreshedOrder refreshed = refreshFromMarketplace(tenantId, platform, orderId);
            if (refreshed == null || refreshed.result().outcome() != TiktokOrderRefreshClient.Outcome.FOUND) {
                countUnknown(key, local);
                throw local;
            }
            if (!refreshed.result().completed()) {
                throw new BusinessException("Only COMPLETED orders can be claimed for loyalty points ("
                        + refreshed.label() + " status: " + refreshed.result().orderStatus() + ")",
                        HttpStatus.BAD_REQUEST, "ORDER_NOT_COMPLETED");
            }
            return claimAfterSync(customerId, tenantId, request);
        }
    }

    private RefreshedOrder refreshFromMarketplace(Long tenantId, String platform, String orderId) {
        if ("shopee".equals(platform)) {
            TiktokOrderRefreshClient.Result shopee = refreshClient.refreshShopee(tenantId, orderId);
            return shopee == null ? null : new RefreshedOrder("Shopee", shopee);
        }
        if ("tiktok_shop".equals(platform)) {
            TiktokOrderRefreshClient.Result tiktok = refreshClient.refresh(tenantId, orderId);
            return tiktok == null ? null : new RefreshedOrder("TikTok", tiktok);
        }
        // Auto-detect: try TikTok first; if not found or not connected, fall back to Shopee.
        TiktokOrderRefreshClient.Result tiktok = refreshClient.refresh(tenantId, orderId);
        if (tiktok != null && tiktok.outcome() == TiktokOrderRefreshClient.Outcome.FOUND) {
            return new RefreshedOrder("TikTok", tiktok);
        }
        TiktokOrderRefreshClient.Result shopee = refreshClient.refreshShopee(tenantId, orderId);
        if (shopee != null && shopee.outcome() == TiktokOrderRefreshClient.Outcome.FOUND) {
            return new RefreshedOrder("Shopee", shopee);
        }
        return tiktok != null ? new RefreshedOrder("TikTok", tiktok)
                : (shopee != null ? new RefreshedOrder("Shopee", shopee) : null);
    }

    private record RefreshedOrder(String label, TiktokOrderRefreshClient.Result result) {
    }

    private LoyaltyClaimDto claimAfterSync(Long customerId, Long tenantId, ClaimPointsRequest request) {
        for (int attempt = 0; attempt < SYNC_WAIT_ATTEMPTS; attempt++) {
            sleeper.sleep(SYNC_WAIT_STEP);
            try {
                return customerService.claimOrderPoints(customerId, tenantId, request);
            } catch (BusinessException e) {
                if (!NOT_SYNCED.contains(e.getErrorCode())) {
                    throw e;
                }
            }
        }
        throw new BusinessException("The order is being synced from the marketplace; try again in a few minutes",
                HttpStatus.CONFLICT, "ORDER_SYNCING");
    }

    private static String attemptsKey(Long tenantId, Long customerId) {
        return "loyalty:claim-unknown:" + tenantId + ":" + customerId;
    }

    private long unknownAttempts(String key) {
        if (redis == null) {
            return 0;
        }
        try {
            String value = redis.opsForValue().get(key);
            return value == null ? 0 : Long.parseLong(value);
        } catch (Exception e) {
            log.warn("Could not read loyalty claim attempts: {}", e.getMessage());
            return 0;
        }
    }

    private void countUnknown(String key, BusinessException e) {
        if (redis == null || !"ORDER_NOT_FOUND".equals(e.getErrorCode())) {
            return;
        }
        try {
            Long count = redis.opsForValue().increment(key);
            if (count != null && count == 1) {
                redis.expire(key, Duration.ofHours(1));
            }
        } catch (Exception ex) {
            log.warn("Could not record loyalty claim attempt: {}", ex.getMessage());
        }
    }

    @FunctionalInterface
    interface Sleeper {
        Sleeper THREAD = d -> {
            try {
                Thread.sleep(d.toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new BusinessException("Claim interrupted", HttpStatus.SERVICE_UNAVAILABLE, "CLAIM_INTERRUPTED");
            }
        };

        void sleep(Duration duration);
    }
}
