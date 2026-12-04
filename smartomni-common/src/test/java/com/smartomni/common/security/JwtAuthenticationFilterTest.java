package com.smartomni.common.security;

import com.smartomni.common.tenant.TenantContext;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class JwtAuthenticationFilterTest {

    @Mock
    private JwtTokenProvider jwtTokenProvider;

    @Mock
    private TokenBlacklistValidator tokenBlacklistValidator;

    @Mock
    private FilterChain filterChain;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("JWT mang role STAFF cũ bị 401 TOKEN_REVOKED dù Redis vẫn ghi ACTIVE")
    void legacyStaffTokenIsRevokedEvenWhenRedisSaysActive() throws Exception {
        String token = "legacy-staff-token";
        MockHttpServletRequest request = new MockHttpServletRequest("PATCH", "/api/v1/orders/1/status");
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();
        when(jwtTokenProvider.parseClaims(token)).thenReturn(mock(io.jsonwebtoken.Claims.class));
        when(jwtTokenProvider.getUserId(token)).thenReturn(10L);
        when(jwtTokenProvider.getRole(token)).thenReturn("STAFF");
        when(jwtTokenProvider.getTenantId(token)).thenReturn(100L);

        new JwtAuthenticationFilter(jwtTokenProvider, tokenBlacklistValidator, stringRedisTemplate)
                .doFilter(request, response, filterChain);

        assertEquals(401, response.getStatus());
        assertTrue(response.getContentAsString().contains("TOKEN_REVOKED"));
        verifyNoInteractions(filterChain);
        assertNull(SecurityContextHolder.getContext().getAuthentication());
        assertNull(TenantContext.getTenantId());
        assertNull(TenantContext.getCurrentRole());
    }

    @Test
    @DisplayName("Từ chối xác thực khi Token nằm trong Blacklist (sau khi logout)")
    void testDoFilter_TokenIsBlacklisted_RejectsAuthentication() throws Exception {
        String token = "blacklisted.jwt.token";
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();

        when(tokenBlacklistValidator.isBlacklisted(token)).thenReturn(true);
        when(jwtTokenProvider.parseClaims(token)).thenReturn(mock(io.jsonwebtoken.Claims.class));

        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(jwtTokenProvider, tokenBlacklistValidator, stringRedisTemplate);
        filter.doFilter(request, response, filterChain);

        assertEquals(401, response.getStatus());
        assertTrue(response.getContentAsString().contains("TOKEN_REVOKED"));
        verifyNoInteractions(filterChain);
        assertNull(SecurityContextHolder.getContext().getAuthentication());
        assertNull(TenantContext.getCurrentUserId());
        assertNull(TenantContext.getTenantId());
    }

    @Test
    void expiredTokenTakesPrecedenceOverBlacklist() throws Exception {
        String token = "expired.jwt.token";
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/products");
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();
        when(jwtTokenProvider.parseClaims(token))
                .thenThrow(new io.jsonwebtoken.ExpiredJwtException(null, null, "expired"));

        new JwtAuthenticationFilter(jwtTokenProvider, tokenBlacklistValidator, stringRedisTemplate)
                .doFilter(request, response, filterChain);

        assertEquals(401, response.getStatus());
        assertTrue(response.getContentAsString().contains("TOKEN_EXPIRED"));
        assertTrue(response.getContentAsString().contains("\"success\":false"));
        verifyNoInteractions(tokenBlacklistValidator, filterChain);
    }

    @Test
    void actuallyExpiredJwtGetsTokenExpiredResponse() throws Exception {
        JwtTokenProvider realProvider = new JwtTokenProvider();
        org.springframework.test.util.ReflectionTestUtils.setField(realProvider, "jwtSecret",
                "1234567890123456789012345678901234567890123456789012345678901234");
        org.springframework.test.util.ReflectionTestUtils.setField(realProvider, "expirationMs", -1000L);
        String token = realProvider.generateToken(42L, "MANAGER", 7L);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/orders");
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();

        new JwtAuthenticationFilter(realProvider, tokenBlacklistValidator, stringRedisTemplate)
                .doFilter(request, response, filterChain);

        assertEquals(401, response.getStatus());
        assertTrue(response.getContentAsString().contains("\"code\":\"TOKEN_EXPIRED\""));
        verifyNoInteractions(filterChain);
    }

    @Test
    @DisplayName("Xác thực thành công và nạp SecurityContext & TenantContext khi Token hợp lệ và không nằm trong Blacklist")
    void testDoFilter_ValidToken_NotBlacklisted_AuthenticatesSuccessfully() throws Exception {
        String token = "valid.jwt.token";
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();

        when(tokenBlacklistValidator.isBlacklisted(token)).thenReturn(false);
        when(jwtTokenProvider.parseClaims(token)).thenReturn(mock(io.jsonwebtoken.Claims.class));
        when(jwtTokenProvider.getUserId(token)).thenReturn(10L);
        when(jwtTokenProvider.getRole(token)).thenReturn("ADMIN");
        when(jwtTokenProvider.getTenantId(token)).thenReturn(100L);

        when(jwtTokenProvider.getTokenVersion(token)).thenReturn(0L);
        when(stringRedisTemplate.opsForValue()).thenReturn(values);
        when(values.get(UserAccessState.key(10L))).thenReturn("ACTIVE:0");

        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(jwtTokenProvider, tokenBlacklistValidator, stringRedisTemplate);
        filter.doFilter(request, response, filterChain);

        verify(filterChain, times(1)).doFilter(request, response);
        assertNotNull(SecurityContextHolder.getContext().getAuthentication());
        assertEquals(10L, SecurityContextHolder.getContext().getAuthentication().getPrincipal());
        assertEquals(10L, TenantContext.getCurrentUserId());
        assertEquals("ADMIN", TenantContext.getCurrentRole());
        assertEquals(100L, TenantContext.getTenantId());
    }

    @Mock
    private org.springframework.data.redis.core.StringRedisTemplate stringRedisTemplate;

    @Mock
    private org.springframework.data.redis.core.ValueOperations<String, String> values;

    @Test
    @DisplayName("Từ chối request với HTTP 403 khi Tenant bị khóa trong Redis (auth:tenant_locked:<tenantId>)")
    void testDoFilter_TenantIsLocked_RejectsWithHttp403Forbidden() throws Exception {
        String token = "valid.tenant.jwt.token";
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();

        when(tokenBlacklistValidator.isBlacklisted(token)).thenReturn(false);
        when(jwtTokenProvider.parseClaims(token)).thenReturn(mock(io.jsonwebtoken.Claims.class));
        when(jwtTokenProvider.getUserId(token)).thenReturn(10L);
        when(jwtTokenProvider.getRole(token)).thenReturn("ADMIN");
        when(jwtTokenProvider.getTenantId(token)).thenReturn(100L);
        when(jwtTokenProvider.getSubdomain(token)).thenReturn("locked-tenant");
        when(jwtTokenProvider.getTokenVersion(token)).thenReturn(0L);
        when(stringRedisTemplate.opsForValue()).thenReturn(values);
        when(values.get(UserAccessState.key(10L))).thenReturn("ACTIVE:0");
        when(stringRedisTemplate.hasKey("auth:tenant_locked:100")).thenReturn(true);

        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(jwtTokenProvider, tokenBlacklistValidator, stringRedisTemplate);
        filter.doFilter(request, response, filterChain);

        // Không cho phép đi tiếp vào filter chain
        verify(filterChain, never()).doFilter(request, response);
        assertEquals(403, response.getStatus());
        assertTrue(response.getContentAsString().contains("TENANT_LOCKED"));
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    @DisplayName("Không xác thực khi Authorization Header không có tiền tố Bearer")
    void testDoFilter_NoBearerHeader_PassesThroughWithoutAuth() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Basic dXNlcjpwYXNz");
        MockHttpServletResponse response = new MockHttpServletResponse();

        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(jwtTokenProvider, tokenBlacklistValidator, stringRedisTemplate);
        filter.doFilter(request, response, filterChain);

        verify(filterChain, times(1)).doFilter(request, response);
        verify(tokenBlacklistValidator, never()).isBlacklisted(anyString());
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void disabledUserTokenIsRejectedBeforeAuthentication() throws Exception {
        String token = "disabled-token";
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/products");
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();
        when(jwtTokenProvider.parseClaims(token)).thenReturn(mock(io.jsonwebtoken.Claims.class));
        when(jwtTokenProvider.getUserId(token)).thenReturn(10L);
        when(jwtTokenProvider.getRole(token)).thenReturn("MANAGER");
        when(jwtTokenProvider.getTokenVersion(token)).thenReturn(0L);
        when(stringRedisTemplate.opsForValue()).thenReturn(values);
        when(values.get(UserAccessState.key(10L))).thenReturn("DISABLED:1");

        new JwtAuthenticationFilter(jwtTokenProvider, tokenBlacklistValidator, stringRedisTemplate)
                .doFilter(request, response, filterChain);

        assertEquals(401, response.getStatus());
        assertTrue(response.getContentAsString().contains("TOKEN_REVOKED"));
        verifyNoInteractions(filterChain);
    }

    @Test
    @DisplayName("JWT MANAGER hợp lệ thuộc tenant đi tiếp và nạp ROLE_MANAGER")
    void managerTokenWithTenantAuthenticates() throws Exception {
        String token = "manager-token";
        MockHttpServletRequest request = new MockHttpServletRequest("PATCH", "/api/v1/orders/1/status");
        request.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse response = new MockHttpServletResponse();
        when(jwtTokenProvider.parseClaims(token)).thenReturn(mock(io.jsonwebtoken.Claims.class));
        when(jwtTokenProvider.getUserId(token)).thenReturn(10L);
        when(jwtTokenProvider.getRole(token)).thenReturn("MANAGER");
        when(jwtTokenProvider.getTenantId(token)).thenReturn(100L);
        when(jwtTokenProvider.getTokenVersion(token)).thenReturn(0L);
        when(stringRedisTemplate.opsForValue()).thenReturn(values);
        when(values.get(UserAccessState.key(10L))).thenReturn("ACTIVE:0");

        new JwtAuthenticationFilter(jwtTokenProvider, tokenBlacklistValidator, stringRedisTemplate)
                .doFilter(request, response, filterChain);

        verify(filterChain).doFilter(request, response);
        assertEquals("MANAGER", TenantContext.getCurrentRole());
        assertEquals(100L, TenantContext.getTenantId());
        assertTrue(SecurityContextHolder.getContext().getAuthentication().getAuthorities()
                .stream().anyMatch(a -> "ROLE_MANAGER".equals(a.getAuthority())));
    }

    @Test
    @DisplayName("shouldNotFilter bỏ qua /api/v1/auth/** (trừ change-password), /api/v1/tenants/onboarding và /error")
    void testShouldNotFilter_PublicAuthOnboardingAndErrorPaths() throws Exception {
        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(jwtTokenProvider, tokenBlacklistValidator, stringRedisTemplate);

        MockHttpServletRequest loginRequest = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        loginRequest.addHeader("Authorization", "Bearer stale.locked.token");
        MockHttpServletRequest onboardingRequest = new MockHttpServletRequest("POST", "/api/v1/tenants/onboarding");
        MockHttpServletRequest errorRequest = new MockHttpServletRequest("GET", "/error");
        MockHttpServletRequest changePasswordRequest = new MockHttpServletRequest("POST", "/api/v1/auth/change-password");
        MockHttpServletRequest protectedRequest = new MockHttpServletRequest("GET", "/api/v1/products");

        assertTrue(filter.shouldNotFilter(loginRequest));
        assertTrue(filter.shouldNotFilter(onboardingRequest));
        assertTrue(filter.shouldNotFilter(errorRequest));
        assertFalse(filter.shouldNotFilter(changePasswordRequest));
        assertFalse(filter.shouldNotFilter(protectedRequest));

        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(loginRequest, response, filterChain);
        verify(filterChain, times(1)).doFilter(loginRequest, response);
        verify(tokenBlacklistValidator, never()).isBlacklisted(anyString());
        verify(jwtTokenProvider, never()).parseClaims(anyString());
    }

    @Test
    @DisplayName("MANAGER chưa thuộc cửa hàng (tenantId=null) bị chặn ở API tenant nhưng được gọi /users/me và /users/me/invitations")
    void unassignedManagerBlockedFromTenantApisButAllowedOnSelfEndpoints() throws Exception {
        String token = "manager.unassigned.token";
        when(tokenBlacklistValidator.isBlacklisted(token)).thenReturn(false);
        when(jwtTokenProvider.parseClaims(token)).thenReturn(mock(io.jsonwebtoken.Claims.class));
        when(jwtTokenProvider.getUserId(token)).thenReturn(20L);
        when(jwtTokenProvider.getRole(token)).thenReturn("MANAGER");
        when(jwtTokenProvider.getTenantId(token)).thenReturn(null);
        when(jwtTokenProvider.getSubdomain(token)).thenReturn(null);
        when(jwtTokenProvider.getTokenVersion(token)).thenReturn(0L);
        when(stringRedisTemplate.opsForValue()).thenReturn(values);
        when(values.get(UserAccessState.key(20L))).thenReturn("ACTIVE:0");

        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(jwtTokenProvider, tokenBlacklistValidator, stringRedisTemplate);

        MockHttpServletRequest tenantApiReq = new MockHttpServletRequest("GET", "/api/v1/products");
        tenantApiReq.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse tenantApiRes = new MockHttpServletResponse();
        filter.doFilter(tenantApiReq, tenantApiRes, filterChain);
        assertEquals(403, tenantApiRes.getStatus());
        assertTrue(tenantApiRes.getContentAsString().contains("MANAGER_NO_TENANT"));
        verify(filterChain, never()).doFilter(tenantApiReq, tenantApiRes);

        MockHttpServletRequest selfInvitationsReq = new MockHttpServletRequest("GET", "/api/v1/users/me/invitations");
        selfInvitationsReq.addHeader("Authorization", "Bearer " + token);
        MockHttpServletResponse selfInvitationsRes = new MockHttpServletResponse();
        filter.doFilter(selfInvitationsReq, selfInvitationsRes, filterChain);
        assertEquals(200, selfInvitationsRes.getStatus());
        verify(filterChain, times(1)).doFilter(selfInvitationsReq, selfInvitationsRes);
    }


    // ---------------------------------------------------------------------
    // Customer global account: token is scoped to the shop being visited
    // ---------------------------------------------------------------------

    private MockHttpServletResponse runCustomer(String path, String host, Long tenantId, String tokenSubdomain)
            throws Exception {
        String token = "customer.jwt";
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        request.setRequestURI(path);
        request.addHeader("Authorization", "Bearer " + token);
        if (host != null) {
            request.addHeader("Host", host);
        }
        MockHttpServletResponse response = new MockHttpServletResponse();
        lenient().when(tokenBlacklistValidator.isBlacklisted(token)).thenReturn(false);
        when(jwtTokenProvider.parseClaims(token)).thenReturn(mock(io.jsonwebtoken.Claims.class));
        when(jwtTokenProvider.getUserId(token)).thenReturn(7L);
        when(jwtTokenProvider.getRole(token)).thenReturn("CUSTOMER");
        when(jwtTokenProvider.getTenantId(token)).thenReturn(tenantId);
        lenient().when(jwtTokenProvider.getSubdomain(token)).thenReturn(tokenSubdomain);
        when(jwtTokenProvider.getTokenVersion(token)).thenReturn(0L);
        when(stringRedisTemplate.opsForValue()).thenReturn(values);
        when(values.get(UserAccessState.key(7L))).thenReturn("ACTIVE:0");
        new JwtAuthenticationFilter(jwtTokenProvider, tokenBlacklistValidator, stringRedisTemplate)
                .doFilter(request, response, filterChain);
        return response;
    }

    @Test
    @DisplayName("Token khách của shop A dùng trên subdomain shop B -> 401 TENANT_MISMATCH")
    void customerTokenOnAnotherShopSubdomainIsRejected() throws Exception {
        MockHttpServletResponse response = runCustomer("/api/v1/loyalty/me", "shopb.lvh.me", 100L, "shopa");

        assertEquals(401, response.getStatus());
        assertTrue(response.getContentAsString().contains("TENANT_MISMATCH"));
        verifyNoInteractions(filterChain);
    }

    @Test
    @DisplayName("Token khách đúng shop của subdomain -> đi tiếp")
    void customerTokenOnItsOwnShopPasses() throws Exception {
        java.util.concurrent.atomic.AtomicReference<Long> tenantInChain = new java.util.concurrent.atomic.AtomicReference<>();
        doAnswer(invocation -> { tenantInChain.set(TenantContext.getTenantId()); return null; })
                .when(filterChain).doFilter(any(), any());
        MockHttpServletResponse response = runCustomer("/api/v1/loyalty/me", "shopa.lvh.me", 100L, "shopa");

        assertEquals(200, response.getStatus());
        assertEquals(100L, tenantInChain.get());
    }

    @Test
    @DisplayName("Không có subdomain (mobile / apex) -> không kiểm tra mismatch")
    void customerTokenWithoutRequestSubdomainPasses() throws Exception {
        MockHttpServletResponse response = runCustomer("/api/v1/loyalty/me", "localhost", 100L, "shopa");

        assertEquals(200, response.getStatus());
        verify(filterChain).doFilter(any(), any());
    }

    @Test
    @DisplayName("Token khách chưa chọn shop chỉ gọi được hồ sơ và danh sách shop")
    void tenantlessCustomerTokenIsLimitedToProfileAndShopList() throws Exception {
        MockHttpServletResponse blocked = runCustomer("/api/v1/loyalty/me", null, null, null);
        assertEquals(403, blocked.getStatus());
        assertTrue(blocked.getContentAsString().contains("CUSTOMER_NO_TENANT"));
        verifyNoInteractions(filterChain);

        TenantContext.clear();
        MockHttpServletResponse shops = runCustomer("/api/v1/loyalty/me/shops", null, null, null);
        assertEquals(200, shops.getStatus());
        verify(filterChain).doFilter(any(), any());
    }


    @Test
    @DisplayName("Path auth có JWT (switch-shop) không để lại TenantContext trên thread sau request")
    void authPathWithTokenClearsTenantContextAfterRequest() throws Exception {
        MockHttpServletResponse response = runCustomer("/api/v1/auth/switch-shop", null, 100L, "shopa");

        assertEquals(200, response.getStatus());
        verify(filterChain).doFilter(any(), any());
        assertNull(TenantContext.getTenantId());
        assertNull(TenantContext.getCurrentSubdomain());
        assertNull(TenantContext.getCurrentUserId());
    }
}
