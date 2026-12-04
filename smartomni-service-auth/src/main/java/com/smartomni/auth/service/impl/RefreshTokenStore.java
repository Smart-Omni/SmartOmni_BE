package com.smartomni.auth.service.impl;

import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Refresh tokens in Redis.
 * <ul>
 *   <li>{@code auth:refresh_token:<token>} = {@code <userId>:<tenantId>} (tenant empty when none).
 *       Tokens issued before V37 hold only {@code <userId>} and are reported as legacy.</li>
 *   <li>One live session per key: {@code auth:user_refresh:<userId>} for managers,
 *       {@code auth:user_refresh:<userId>:<tenantId>} for customers, so a customer signing in to shop B
 *       keeps their shop A session.</li>
 *   <li>{@code auth:user_refresh_set:<userId>} lists every session key of the user, so logout,
 *       password change and account disable revoke all of them without a KEYS scan.</li>
 * </ul>
 */
public class RefreshTokenStore {

    public static final String REDIS_PREFIX_REFRESH = "auth:refresh_token:";
    public static final String REDIS_PREFIX_USER_REFRESH = "auth:user_refresh:";
    public static final String REDIS_PREFIX_USER_REFRESH_SET = "auth:user_refresh_set:";

    private final StringRedisTemplate redis;

    public RefreshTokenStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** Session stored for a refresh token. {@code legacy} = issued before shop-scoped tokens (no tenant recorded). */
    public record Session(Long userId, Long tenantId, boolean legacy) {
    }

    /**
     * Issues a new refresh token and replaces the previous token of the same session key.
     *
     * @param perShop true for customers: one session per (user, shop) instead of one per user
     */
    public String issue(Long userId, Long tenantId, boolean perShop, long ttlMs) {
        String sessionKey = sessionKey(userId, tenantId, perShop);
        ValueOperations<String, String> values = redis.opsForValue();
        String oldToken = values.get(sessionKey);
        if (oldToken != null) {
            redis.delete(REDIS_PREFIX_REFRESH + oldToken);
        }

        String token = UUID.randomUUID().toString();
        values.set(REDIS_PREFIX_REFRESH + token, userId + ":" + (tenantId == null ? "" : tenantId),
                ttlMs, TimeUnit.MILLISECONDS);
        values.set(sessionKey, token, ttlMs, TimeUnit.MILLISECONDS);

        SetOperations<String, String> sets = redis.opsForSet();
        if (sets != null) {
            String setKey = REDIS_PREFIX_USER_REFRESH_SET + userId;
            sets.add(setKey, sessionKey);
            redis.expire(setKey, ttlMs, TimeUnit.MILLISECONDS);
        }
        return token;
    }

    public Optional<Session> resolve(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        String value = redis.opsForValue().get(REDIS_PREFIX_REFRESH + token);
        return parse(value);
    }

    static Optional<Session> parse(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        try {
            int sep = value.indexOf(':');
            if (sep < 0) {
                return Optional.of(new Session(Long.valueOf(value.trim()), null, true));
            }
            Long userId = Long.valueOf(value.substring(0, sep).trim());
            String tenant = value.substring(sep + 1).trim();
            return Optional.of(new Session(userId, tenant.isEmpty() ? null : Long.valueOf(tenant), false));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    /** Deletes one refresh token (rotation). */
    public void consume(String token) {
        if (token != null) {
            redis.delete(REDIS_PREFIX_REFRESH + token);
        }
    }

    /** Revokes every refresh token of the user: all shop sessions plus the legacy single-session key. */
    public void revokeAll(Long userId) {
        if (userId == null) {
            return;
        }
        String setKey = REDIS_PREFIX_USER_REFRESH_SET + userId;
        Set<String> sessionKeys = new LinkedHashSet<>();
        sessionKeys.add(REDIS_PREFIX_USER_REFRESH + userId);
        SetOperations<String, String> sets = redis.opsForSet();
        if (sets != null) {
            Set<String> members = sets.members(setKey);
            if (members != null) {
                sessionKeys.addAll(members);
            }
        }
        ValueOperations<String, String> values = redis.opsForValue();
        for (String sessionKey : sessionKeys) {
            String token = values.get(sessionKey);
            if (token != null) {
                redis.delete(REDIS_PREFIX_REFRESH + token);
            }
            redis.delete(sessionKey);
        }
        redis.delete(setKey);
    }

    static String sessionKey(Long userId, Long tenantId, boolean perShop) {
        if (!perShop) {
            return REDIS_PREFIX_USER_REFRESH + userId;
        }
        return REDIS_PREFIX_USER_REFRESH + userId + ":" + (tenantId == null ? "" : tenantId);
    }
}
