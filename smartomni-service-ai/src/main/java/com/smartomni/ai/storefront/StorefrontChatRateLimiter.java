package com.smartomni.ai.storefront;

import com.smartomni.common.exception.BusinessException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Fixed-window Redis counters (INCR + EXPIRE on the first hit) for the anonymous chatbot:
 * one per client IP and one per shop. Redis being down fails open (logged), so the chatbot stays usable.
 */
@Slf4j
@Component
public class StorefrontChatRateLimiter {

    static final String KEY_PREFIX = "storefront-chat:";
    static final String ERROR_CODE = "STOREFRONT_CHAT_RATE_LIMITED";

    private final StringRedisTemplate redis;
    private final StorefrontChatProperties properties;

    @Autowired
    public StorefrontChatRateLimiter(ObjectProvider<StringRedisTemplate> redis, StorefrontChatProperties properties) {
        this(redis.getIfAvailable(), properties);
    }

    StorefrontChatRateLimiter(StringRedisTemplate redis, StorefrontChatProperties properties) {
        this.redis = redis;
        this.properties = properties;
    }

    public void check(String clientIp, long tenantId) {
        hit(KEY_PREFIX + "ip:" + (clientIp == null || clientIp.isBlank() ? "unknown" : clientIp),
                properties.getIpLimit(), Duration.ofMinutes(properties.getIpWindowMinutes()));
        hit(KEY_PREFIX + "shop:" + tenantId,
                properties.getShopLimit(), Duration.ofMinutes(properties.getShopWindowMinutes()));
    }

    private void hit(String key, int limit, Duration window) {
        if (redis == null || limit <= 0) {
            return;
        }
        Long count;
        try {
            count = redis.opsForValue().increment(key);
            if (count != null && count == 1L) {
                redis.expire(key, window);
            }
        } catch (Exception ex) {
            log.warn("Storefront chat rate limit skipped, Redis unavailable: {}", ex.getClass().getSimpleName());
            return;
        }
        if (count != null && count > limit) {
            throw new BusinessException(
                    "Bạn hỏi hơi nhanh, vui lòng thử lại sau ít phút.",
                    HttpStatus.TOO_MANY_REQUESTS,
                    ERROR_CODE);
        }
    }
}
