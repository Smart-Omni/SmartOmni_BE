package com.smartomni.common.security;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Tiện ích kiểm tra các đường dẫn công khai (/api/v1/auth/**, /api/v1/tenants/onboarding, /error)
 * để đồng bộ quy tắc miễn trừ trên các Filter ngữ cảnh/JWT.
 */
public final class PublicEndpointPaths {

    public static final String[] PUBLIC_AUTH_ONBOARDING_ERROR = {
            "/api/v1/auth/**",
            "/api/v1/tenants/onboarding",
            "/error"
    };

    /**
     * Public storefront chatbot. Skips JWT/tenant filters so a stale token cannot break an anonymous call;
     * the controller opens the tenant scope from the path itself.
     */
    public static final String STOREFRONT_CHAT_PREFIX = "/api/v1/ai/public/storefront/";

    private static final String AUTH_CHANGE_PASSWORD = "/api/v1/auth/change-password";
    /** Requires the customer's access token, so the JWT filter must run on it. */
    public static final String AUTH_SWITCH_SHOP = "/api/v1/auth/switch-shop";

    private PublicEndpointPaths() {
    }

    public static boolean isBypassedForTenantFilters(HttpServletRequest request) {
        if (request == null) {
            return false;
        }
        return isBypassedPath(request.getRequestURI(), true)
                || isBypassedPath(request.getServletPath(), true);
    }

    public static boolean isBypassedForJwtFilter(HttpServletRequest request) {
        if (request == null) {
            return false;
        }
        return isBypassedPath(request.getRequestURI(), false)
                || isBypassedPath(request.getServletPath(), false);
    }

    private static boolean isBypassedPath(String path, boolean includeChangePassword) {
        if (path == null || path.isEmpty()) {
            return false;
        }
        if (!includeChangePassword && (AUTH_CHANGE_PASSWORD.equals(path) || AUTH_SWITCH_SHOP.equals(path))) {
            return false;
        }
        return path.startsWith("/api/v1/auth/")
                || "/api/v1/auth".equals(path)
                || path.startsWith("/api/v1/tenants/onboarding")
                || path.startsWith(STOREFRONT_CHAT_PREFIX)
                || "/error".equals(path)
                || path.startsWith("/error/");
    }
}

