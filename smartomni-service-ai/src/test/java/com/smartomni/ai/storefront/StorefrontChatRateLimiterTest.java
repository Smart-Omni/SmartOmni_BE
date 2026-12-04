package com.smartomni.ai.storefront;

import com.smartomni.common.exception.BusinessException;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpStatus;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class StorefrontChatRateLimiterTest {

    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> ops = mock(ValueOperations.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final StorefrontChatProperties props = new StorefrontChatProperties();

    StorefrontChatRateLimiterTest() {
        when(redis.opsForValue()).thenReturn(ops);
    }

    @Test
    void firstHitStartsTheWindowAndUnderLimitPasses() {
        when(ops.increment(anyString())).thenReturn(1L);

        new StorefrontChatRateLimiter(redis, props).check("1.2.3.4", 7L);

        verify(redis).expire("storefront-chat:ip:1.2.3.4", Duration.ofMinutes(10));
        verify(redis).expire("storefront-chat:shop:7", Duration.ofMinutes(60));
    }

    @Test
    void overIpLimitThrows429() {
        when(ops.increment("storefront-chat:ip:1.2.3.4")).thenReturn(21L);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> new StorefrontChatRateLimiter(redis, props).check("1.2.3.4", 7L));

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, ex.getHttpStatus());
        assertEquals("STOREFRONT_CHAT_RATE_LIMITED", ex.getErrorCode());
    }

    @Test
    void overShopLimitThrows429() {
        when(ops.increment("storefront-chat:ip:1.2.3.4")).thenReturn(2L);
        when(ops.increment("storefront-chat:shop:7")).thenReturn(501L);

        assertThrows(BusinessException.class, () -> new StorefrontChatRateLimiter(redis, props).check("1.2.3.4", 7L));
    }

    @Test
    void redisDownFailsOpen() {
        when(ops.increment(anyString())).thenThrow(new RedisConnectionFailureException("down"));

        assertDoesNotThrow(() -> new StorefrontChatRateLimiter(redis, props).check("1.2.3.4", 7L));
        assertDoesNotThrow(() -> new StorefrontChatRateLimiter((StringRedisTemplate) null, props).check("1.2.3.4", 7L));
    }
}
