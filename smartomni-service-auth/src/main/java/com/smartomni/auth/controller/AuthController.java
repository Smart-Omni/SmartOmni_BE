package com.smartomni.auth.controller;

import com.smartomni.auth.dto.AuthResponse;
import com.smartomni.auth.dto.ChangePasswordRequest;
import com.smartomni.auth.dto.ForgotPasswordRequest;
import com.smartomni.auth.dto.LoginRequest;
import com.smartomni.auth.dto.RefreshTokenRequest;
import com.smartomni.auth.dto.RegisterRequest;
import com.smartomni.auth.dto.ResetPasswordRequest;
import com.smartomni.auth.dto.SwitchShopRequest;
import com.smartomni.auth.service.AuthService;
import com.smartomni.common.constant.AppConstants;
import com.smartomni.common.dto.ApiResponse;
import com.smartomni.common.exception.BusinessException;
import com.smartomni.common.tenant.SubdomainContextFilter;
import com.smartomni.common.tenant.TenantContext;
import com.smartomni.common.tenant.TenantProperties;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Controller cho các API Xác thực, cấp phát/làm mới Token, Đăng xuất, Đăng ký
 * và Quản lý Mật khẩu.
 */
@RestController
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;

    @Autowired(required = false)
    private SubdomainContextFilter subdomainContextFilter;

    /**
     * POST /api/v1/auth/register hoặc /api/auth/register
     * Đăng ký tài khoản người dùng mới (kiểm tra email trùng, hash password, gán
     * role mặc định CUSTOMER).
     */
    @PostMapping("/api/v1/auth/register")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<AuthResponse> register(@Valid @RequestBody RegisterRequest request,
                                              HttpServletRequest httpRequest) {
        return withRequestShop(httpRequest, () ->
                ApiResponse.success("Đăng ký tài khoản thành công", authService.register(request)));
    }

    /**
     * POST /api/v1/auth/login hoặc /api/auth/login
     * Đăng nhập hệ thống, kiểm tra xác thực, multi-tenancy, lưu Refresh Token vào
     * Redis và cấp phát JWT. Khách hàng nhận token cho cửa hàng đang truy cập.
     */
    @PostMapping("/api/v1/auth/login")
    public ApiResponse<AuthResponse> login(@Valid @RequestBody LoginRequest request,
                                           HttpServletRequest httpRequest) {
        return withRequestShop(httpRequest, () ->
                ApiResponse.success("Đăng nhập thành công", authService.login(request)));
    }

    /**
     * POST /api/v1/auth/refresh hoặc /api/auth/refresh
     * Cấp lại Access Token mới dựa trên Refresh Token lưu trong Redis.
     */
    @PostMapping("/api/v1/auth/refresh")
    public ApiResponse<AuthResponse> refreshToken(@Valid @RequestBody RefreshTokenRequest request,
                                                  HttpServletRequest httpRequest) {
        return withRequestShop(httpRequest, () ->
                ApiResponse.success("Làm mới token thành công", authService.refreshToken(request)));
    }

    /**
     * POST /api/v1/auth/switch-shop
     * Khách hàng (ROLE_CUSTOMER, access token hợp lệ) chuyển sang/tham gia cửa hàng khác;
     * trả access và refresh token mới cho cửa hàng đó.
     */
    @PostMapping("/api/v1/auth/switch-shop")
    public ApiResponse<AuthResponse> switchShop(@RequestBody SwitchShopRequest request) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        boolean customer = auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> ("ROLE_" + AppConstants.ROLE_CUSTOMER).equals(a.getAuthority()));
        if (!customer) {
            throw new BusinessException("Chỉ tài khoản khách hàng được chuyển cửa hàng", HttpStatus.FORBIDDEN, "FORBIDDEN_ROLE");
        }
        return ApiResponse.success("Đã chuyển cửa hàng", authService.switchShop(resolveCurrentUserId(), request));
    }

    /**
     * POST /api/v1/auth/logout hoặc /api/auth/logout
     * Đăng xuất hệ thống: đưa Access Token vào Redis Blacklist và hủy Refresh
     * Token.
     */
    @PostMapping("/api/v1/auth/logout")
    public ApiResponse<Void> logout(
            @RequestHeader(value = AppConstants.HEADER_AUTHORIZATION, required = false) String authHeader) {
        authService.logout(authHeader);
        return ApiResponse.success("Đăng xuất thành công", null);
    }

    /**
     * POST /api/v1/auth/change-password hoặc /api/auth/change-password
     * Đổi mật khẩu cho người dùng hiện tại (nhận currentPassword, newPassword,
     * confirmPassword và kiểm tra mật khẩu cũ).
     */
    @PostMapping("/api/v1/auth/change-password")
    public ApiResponse<Void> changePassword(@Valid @RequestBody ChangePasswordRequest request) {
        Long userId = resolveCurrentUserId();
        authService.changePassword(userId, request);
        return ApiResponse.success("Đổi mật khẩu thành công", null);
    }

    /**
     * POST /api/v1/auth/forgot-password hoặc /api/auth/forgot-password
     * Yêu cầu gửi mã / đường dẫn đặt lại mật khẩu qua email.
     */
    @PostMapping("/api/v1/auth/forgot-password")
    public ApiResponse<Void> forgotPassword(@Valid @RequestBody ForgotPasswordRequest request) {
        authService.forgotPassword(request.getEmail());
        return ApiResponse.success("Nếu email tồn tại trong hệ thống, hướng dẫn đặt lại mật khẩu đã được gửi", null);
    }

    /**
     * POST /api/v1/auth/reset-password hoặc /api/auth/reset-password
     * Đặt lại mật khẩu mới thông qua reset token.
     */
    @PostMapping("/api/v1/auth/reset-password")
    public ApiResponse<Void> resetPassword(@Valid @RequestBody ResetPasswordRequest request) {
        if (request.getConfirmPassword() != null && !request.getConfirmPassword().trim().isEmpty()
                && !request.getNewPassword().equals(request.getConfirmPassword())) {
            throw new BusinessException("Mật khẩu xác nhận không khớp với mật khẩu mới", HttpStatus.BAD_REQUEST,
                    "PASSWORD_MISMATCH");
        }
        authService.resetPassword(request.getToken(), request.getNewPassword());
        return ApiResponse.success("Đặt lại mật khẩu thành công", null);
    }

    /**
     * POST /internal/auth/tenants/{tenantId}/evict
     * Endpoint nội bộ thu hồi toàn bộ phiên đăng nhập của Tenant bị khóa (chỉ cho phép INTERNAL_SERVICE hoặc SUPER_ADMIN).
     */
    @PreAuthorize("hasAnyRole('INTERNAL_SERVICE', 'SUPER_ADMIN')")
    @PostMapping("/internal/auth/tenants/{tenantId}/evict")
    public ApiResponse<Void> evictTenantSessions(@PathVariable Long tenantId) {
        authService.evictTenantSessions(tenantId);
        return ApiResponse.success("Đã thu hồi toàn bộ phiên của Tenant " + tenantId, null);
    }

    /**
     * /api/v1/auth/** bypasses SubdomainContextFilter, so resolve the shop of the request here:
     * X-Tenant-Subdomain (always overwritten by nginx from the Host) or the Host itself.
     */
    private <T> T withRequestShop(HttpServletRequest httpRequest, java.util.function.Supplier<T> action) {
        // Always take the shop from this request (never a value left on the thread), then restore.
        String previousSubdomain = TenantContext.getCurrentSubdomain();
        String requestSubdomain = null;
        if (httpRequest != null) {
            SubdomainContextFilter resolver = subdomainContextFilter != null
                    ? subdomainContextFilter
                    : new SubdomainContextFilter(new TenantProperties());
            String extracted = resolver.extractSubdomain(httpRequest);
            if (extracted != null && resolver.isSubdomainAllowed(extracted)) {
                requestSubdomain = extracted;
            }
        }
        TenantContext.setCurrentSubdomain(requestSubdomain);
        try {
            return action.get();
        } finally {
            TenantContext.setCurrentSubdomain(previousSubdomain);
        }
    }

    private Long resolveCurrentUserId() {
        Long userId = TenantContext.getCurrentUserId();
        if (userId != null) {
            return userId;
        }
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated()) {
            Object principal = auth.getPrincipal();
            if (principal instanceof Long id) {
                return id;
            } else if (principal instanceof Number num) {
                return num.longValue();
            } else if (principal instanceof String str && !"anonymousUser".equalsIgnoreCase(str)) {
                try {
                    return Long.parseLong(str);
                } catch (NumberFormatException ignored) {
                }
            }
        }
        throw new BusinessException("Chưa đăng nhập hoặc phiên làm việc đã hết hạn", HttpStatus.UNAUTHORIZED,
                "UNAUTHORIZED");
    }
}
