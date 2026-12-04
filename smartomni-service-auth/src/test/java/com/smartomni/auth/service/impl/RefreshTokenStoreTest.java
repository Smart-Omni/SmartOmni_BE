package com.smartomni.auth.service.impl;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RefreshTokenStoreTest {

    @Test
    void parsesShopScopedAndLegacyValues() {
        RefreshTokenStore.Session scoped = RefreshTokenStore.parse("7:200").orElseThrow();
        assertEquals(7L, scoped.userId());
        assertEquals(200L, scoped.tenantId());
        assertFalse(scoped.legacy());

        RefreshTokenStore.Session tenantless = RefreshTokenStore.parse("7:").orElseThrow();
        assertNull(tenantless.tenantId());
        assertFalse(tenantless.legacy());

        RefreshTokenStore.Session legacy = RefreshTokenStore.parse("7").orElseThrow();
        assertEquals(7L, legacy.userId());
        assertTrue(legacy.legacy());

        assertTrue(RefreshTokenStore.parse("garbage").isEmpty());
        assertTrue(RefreshTokenStore.parse(null).isEmpty());
    }

    @Test
    void customerSessionsAreKeyedPerShopAndManagerPerUser() {
        assertEquals("auth:user_refresh:7:200", RefreshTokenStore.sessionKey(7L, 200L, true));
        assertEquals("auth:user_refresh:7:", RefreshTokenStore.sessionKey(7L, null, true));
        assertEquals("auth:user_refresh:1", RefreshTokenStore.sessionKey(1L, 100L, false));
    }
}
