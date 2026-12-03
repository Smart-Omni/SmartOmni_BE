package com.smartomni.auth.service.impl;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.Set;

import static org.mockito.Mockito.*;

class UserRefreshTokenRevokerTest {
    @Test void revokesOnlyExactUserAndReverseTokenKey() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked") ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get("auth:user_refresh:1")).thenReturn("token-1");

        new UserRefreshTokenRevoker(redis).revoke(1L);

        verify(redis).delete("auth:refresh_token:token-1");
        verify(redis).delete("auth:user_refresh:1");
        verify(redis).delete("auth:user_refresh_set:1");
        verify(redis, never()).keys(anyString());
        verify(redis, never()).delete("auth:user_refresh:10");
    }

    @Test void missingTokenStillDeletesExactUserKey() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked") ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);

        new UserRefreshTokenRevoker(redis).revoke(1L);

        verify(redis).delete("auth:user_refresh:1");
        verify(redis).delete("auth:user_refresh_set:1");
        verify(redis, times(2)).delete(anyString());
    }

    @Test void revokesEveryShopSessionOfACustomer() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked") ValueOperations<String, String> values = mock(ValueOperations.class);
        @SuppressWarnings("unchecked") SetOperations<String, String> sets = mock(SetOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(redis.opsForSet()).thenReturn(sets);
        when(sets.members("auth:user_refresh_set:7")).thenReturn(Set.of("auth:user_refresh:7:100", "auth:user_refresh:7:200"));
        when(values.get("auth:user_refresh:7:100")).thenReturn("token-a");
        when(values.get("auth:user_refresh:7:200")).thenReturn("token-b");

        new UserRefreshTokenRevoker(redis).revoke(7L);

        verify(redis).delete("auth:refresh_token:token-a");
        verify(redis).delete("auth:refresh_token:token-b");
        verify(redis).delete("auth:user_refresh:7:100");
        verify(redis).delete("auth:user_refresh:7:200");
        verify(redis).delete("auth:user_refresh_set:7");
    }
}
