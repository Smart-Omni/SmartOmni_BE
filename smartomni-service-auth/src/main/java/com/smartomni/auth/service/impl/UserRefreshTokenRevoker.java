package com.smartomni.auth.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class UserRefreshTokenRevoker {
    private final StringRedisTemplate redis;

    /** Revokes every refresh token of the user (all shop sessions for a customer). */
    public void revoke(Long userId) {
        new RefreshTokenStore(redis).revokeAll(userId);
    }
}
