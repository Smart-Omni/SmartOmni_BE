package com.smartomni.auth.service.impl;

import com.smartomni.auth.dto.AuthResponse;
import com.smartomni.auth.dto.ChangePasswordRequest;
import com.smartomni.auth.dto.LoginRequest;
import com.smartomni.auth.dto.RefreshTokenRequest;
import com.smartomni.auth.dto.RegisterRequest;
import com.smartomni.auth.dto.SwitchShopRequest;
import com.smartomni.auth.entity.PasswordResetToken;
import com.smartomni.auth.entity.User;
import com.smartomni.auth.repository.CustomerMembershipRepository;
import com.smartomni.auth.repository.PasswordResetTokenRepository;
import com.smartomni.auth.repository.TenantLookupRepository;
import com.smartomni.auth.repository.TenantLookupRepository.TenantLookup;
import com.smartomni.auth.repository.UserRepository;
import com.smartomni.auth.service.AuthService;
import com.smartomni.auth.service.EmailService;
import com.smartomni.auth.service.UserLoginAttemptService;
import com.smartomni.common.constant.AppConstants;
import com.smartomni.common.exception.BusinessException;
import com.smartomni.common.exception.InvalidTokenException;
import com.smartomni.common.exception.ResourceNotFoundException;
import com.smartomni.common.persistence.RlsSession;
import com.smartomni.common.security.JwtTokenProvider;
import com.smartomni.common.security.UserAccessState;
import com.smartomni.common.tenant.TenantContext;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuthServiceImpl implements AuthService {

    private static final int MAX_FAILED_ATTEMPTS = 5;
    private static final long LOCK_DURATION_MINUTES = 15;
    private static final long RESET_TOKEN_TTL_MINUTES = 30;

    public static final String REDIS_PREFIX_REFRESH = RefreshTokenStore.REDIS_PREFIX_REFRESH;
    public static final String REDIS_PREFIX_USER_REFRESH = RefreshTokenStore.REDIS_PREFIX_USER_REFRESH;
    public static final String REDIS_PREFIX_BLACKLIST = AppConstants.REDIS_PREFIX_BLACKLIST;

    private final UserRepository userRepository;
    private final TenantLookupRepository tenantLookupRepository;
    private final CustomerMembershipRepository customerMembershipRepository;
    private final PasswordResetTokenRepository resetTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;
    private final EntityManager entityManager;
    private final StringRedisTemplate stringRedisTemplate;
    private final UserLoginAttemptService userLoginAttemptService;
    private final EmailService emailService;

    @Value("${smartomni.jwt.expiration-ms:86400000}")
    private long expirationMs;

    @Value("${smartomni.jwt.refresh-expiration-ms:604800000}")
    private long refreshExpirationMs;

    @Override
    @Transactional
    public AuthResponse register(RegisterRequest request) {
        log.info("Processing standard register request for email: {}", request.getEmail());
        String email = request.getEmail().trim().toLowerCase(Locale.ROOT);

        setRlsContext("app.auth_email", email);
        setRlsContext("app.user_role", "super_admin");

        if (userRepository.findByEmail(email).isPresent()) {
            throw new BusinessException("Email đã được sử dụng trong hệ thống", HttpStatus.CONFLICT, "EMAIL_ALREADY_EXISTS");
        }

        User.UserRole targetRole = resolveSelfRegisterRole(request.getRole());

        // CUSTOMER là tài khoản toàn cục (tenant_id = NULL). Nếu biết cửa hàng đang truy cập
        // (subdomain từ host/header, body hoặc tenantId) thì tham gia cửa hàng đó và cấp token cho cửa hàng đó.
        // MANAGER tự đăng ký (Guest) cũng có tenantId = null, không gắn cửa hàng.
        TenantLookup targetTenant = null;
        if (targetRole == User.UserRole.CUSTOMER) {
            targetTenant = resolveTargetTenant(requestedSubdomain(request.getSubdomain()), request.getTenantId())
                    .orElse(null);
        }

        User user = User.builder()
                .email(email)
                .passwordHash(passwordEncoder.encode(request.getPassword()))
                .fullName(request.getFullName().trim())
                .phone(registeredPhone(request.getPhone(), targetRole))
                .avatar(request.getAvatar() != null && !request.getAvatar().trim().isEmpty() ? request.getAvatar().trim() : null)
                .role(targetRole)
                .status(User.UserStatus.ACTIVE)
                .failedLoginAttempts(0)
                .build();
        user.setTenantId(null);

        setRlsContext("app.auth_email", email);
        setRlsContext("app.user_role", "super_admin");
        User savedUser = userRepository.save(user);

        Long sessionTenantId = targetTenant != null ? targetTenant.id() : null;
        String sessionSubdomain = targetTenant != null ? targetTenant.subdomain() : null;
        if (targetTenant != null) {
            customerMembershipRepository.join(targetTenant.id(), savedUser.getId());
        }
        log.info("Successfully registered new user ID: {}, role: {}, shop: {}",
                savedUser.getId(), savedUser.getRole(), sessionTenantId);

        return issueSession(savedUser, sessionTenantId, sessionSubdomain);
    }

    @Override
    @Transactional
    public AuthResponse login(LoginRequest request) {
        log.info("Processing login request for email: {}", request.getEmail());

        // Thiết lập context RLS cho truy vấn trước khi cấp JWT
        setRlsContext("app.auth_email", request.getEmail());

        User user = userRepository.findByEmail(request.getEmail())
                .orElseThrow(() -> new BusinessException("Email hoặc mật khẩu không chính xác", HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS"));

        // FR-007: Kiểm tra brute-force lock
        if (user.getLockedUntil() != null && user.getLockedUntil().isAfter(Instant.now())) {
            log.warn("Account temporarily locked for user id: {}", user.getId());
            throw new BusinessException("Tài khoản đang bị tạm khóa do nhập sai mật khẩu quá 5 lần. Vui lòng thử lại sau.",
                    HttpStatus.FORBIDDEN, "ACCOUNT_TEMP_LOCKED");
        }

        if (user.getStatus() == User.UserStatus.DISABLED) {
            log.warn("Account is disabled for user id: {}", user.getId());
            throw new BusinessException("Tài khoản đã bị vô hiệu hóa", HttpStatus.FORBIDDEN, "ACCOUNT_DISABLED");
        }

        // Xác thực mật khẩu với BCrypt
        if (!passwordEncoder.matches(request.getPassword(), user.getPasswordHash())) {
            log.warn("Password mismatch for user id: {}", user.getId());
            userLoginAttemptService.recordFailedAttempt(user.getId());
            throw new BusinessException("Email hoặc mật khẩu không chính xác", HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS");
        }

        // FR-003: Multi-tenancy. Bypass RLS bảng tenants cho request chưa xác thực.
        setRlsContext("app.user_role", "super_admin");
        Optional<TenantLookup> requestedTenant =
                resolveTargetTenant(requestedSubdomain(request.getSubdomain()), request.getTenantId());

        Long sessionTenantId;
        String sessionSubdomain = null;
        if (isCustomer(user)) {
            // Khách dùng chung mọi shop: phiên gắn với shop đang truy cập, không phải shop của tài khoản.
            TenantLookup shop = requestedTenant.orElseGet(() -> singleMembershipShop(user.getId()).orElse(null));
            sessionTenantId = shop != null ? shop.id() : null;
            if (shop != null) {
                sessionSubdomain = shop.subdomain();
                customerMembershipRepository.join(shop.id(), user.getId());
            }
        } else {
            // Nhân viên gắn cứng một tenant như trước.
            if (requestedTenant.isPresent()) {
                TenantLookup tenant = requestedTenant.get();
                if (user.getRole() != User.UserRole.SUPER_ADMIN && user.getTenantId() != null
                        && !user.getTenantId().equals(tenant.id())) {
                    throw new BusinessException("Tài khoản không thuộc cửa hàng '" + tenant.subdomain() + "'",
                            HttpStatus.UNAUTHORIZED, "INVALID_TENANT");
                }
                sessionSubdomain = tenant.subdomain();
            } else if (user.getTenantId() != null) {
                Optional<TenantLookup> userTenant = tenantLookupRepository.findById(user.getTenantId());
                if (userTenant.isPresent()) {
                    TenantLookup tenant = userTenant.get();
                    if (tenant.isLocked()) {
                        throw new BusinessException("Tổ chức/Tenant của bạn đã bị khóa. Vui lòng liên hệ quản trị viên.",
                                HttpStatus.FORBIDDEN, "TENANT_LOCKED");
                    }
                    sessionSubdomain = tenant.subdomain();
                }
            }
            sessionTenantId = user.getTenantId();
        }

        // Đăng nhập thành công -> Reset số lần đăng nhập sai
        userLoginAttemptService.resetFailedAttempts(user.getId());
        user.setFailedLoginAttempts(0);
        user.setLockedUntil(null);
        userRepository.save(user);

        return issueSession(user, sessionTenantId, sessionSubdomain);
    }

    @Override
    @Transactional(readOnly = true)
    public AuthResponse refreshToken(RefreshTokenRequest request) {
        if (request == null || request.getRefreshToken() == null || request.getRefreshToken().trim().isEmpty()) {
            throw new InvalidTokenException("Refresh token không được để trống");
        }

        String refreshToken = request.getRefreshToken().trim();
        RefreshTokenStore.Session session = refreshTokens().resolve(refreshToken)
                .orElseThrow(() -> {
                    log.warn("Refresh token not found or expired in Redis");
                    return new InvalidTokenException("Refresh token không hợp lệ hoặc đã hết hạn");
                });

        Long userId = session.userId();
        setRlsContext("app.auth_user_id", userId.toString());

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Người dùng không tồn tại"));

        if (user.getStatus() == User.UserStatus.DISABLED) {
            throw new BusinessException("Tài khoản đã bị vô hiệu hóa", HttpStatus.FORBIDDEN, "ACCOUNT_DISABLED");
        }

        if (user.getLockedUntil() != null && user.getLockedUntil().isAfter(Instant.now())) {
            throw new BusinessException("Tài khoản đang bị tạm khóa", HttpStatus.FORBIDDEN, "ACCOUNT_TEMP_LOCKED");
        }

        setRlsContext("app.user_role", "super_admin");
        Long sessionTenantId;
        String sessionSubdomain = null;
        if (isCustomer(user)) {
            sessionTenantId = session.legacy()
                    ? legacyCustomerSessionTenant(user.getId(), request.getSubdomain())
                    : session.tenantId();
            if (sessionTenantId != null) {
                TenantLookup tenant = tenantLookupRepository.findById(sessionTenantId)
                        .orElseThrow(() -> new BusinessException("Không tìm thấy cửa hàng",
                                HttpStatus.NOT_FOUND, "STORE_NOT_FOUND"));
                if (tenant.isLocked()) {
                    throw new BusinessException("Tổ chức/Tenant đã bị khóa", HttpStatus.FORBIDDEN, "TENANT_LOCKED");
                }
                if (!customerMembershipRepository.isMember(tenant.id(), user.getId())) {
                    throw new BusinessException("Tài khoản chưa tham gia cửa hàng này",
                            HttpStatus.UNAUTHORIZED, "INVALID_TENANT");
                }
                sessionSubdomain = tenant.subdomain();
            }
        } else {
            sessionTenantId = user.getTenantId();
            if (sessionTenantId != null) {
                Optional<TenantLookup> userTenant = tenantLookupRepository.findById(sessionTenantId);
                if (userTenant.isPresent()) {
                    TenantLookup tenant = userTenant.get();
                    if (tenant.isLocked()) {
                        throw new BusinessException("Tổ chức/Tenant đã bị khóa", HttpStatus.FORBIDDEN, "TENANT_LOCKED");
                    }
                    sessionSubdomain = tenant.subdomain();
                }
            }
        }

        // Rotate Refresh Token: Xóa token cũ và cấp token mới cho cùng phiên
        refreshTokens().consume(refreshToken);
        return issueSession(user, sessionTenantId, sessionSubdomain);
    }

    @Override
    @Transactional
    public AuthResponse switchShop(Long userId, SwitchShopRequest request) {
        if (userId == null) {
            throw new BusinessException("Chưa đăng nhập hoặc phiên làm việc đã hết hạn", HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
        }
        setRlsContext("app.auth_user_id", userId.toString());
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Người dùng không tồn tại"));
        if (!isCustomer(user)) {
            throw new BusinessException("Chỉ tài khoản khách hàng được chuyển cửa hàng", HttpStatus.FORBIDDEN, "FORBIDDEN_ROLE");
        }
        if (user.getStatus() == User.UserStatus.DISABLED) {
            throw new BusinessException("Tài khoản đã bị vô hiệu hóa", HttpStatus.FORBIDDEN, "ACCOUNT_DISABLED");
        }

        setRlsContext("app.user_role", "super_admin");
        String subdomain = request != null ? normalizeSubdomain(request.getSubdomain()) : null;
        Long tenantId = request != null ? request.getTenantId() : null;
        TenantLookup shop = resolveTargetTenant(subdomain, tenantId)
                .orElseThrow(() -> new BusinessException("Vui lòng chọn cửa hàng", HttpStatus.BAD_REQUEST, "STORE_REQUIRED"));
        customerMembershipRepository.join(shop.id(), user.getId());
        log.info("Customer {} switched to shop {}", user.getId(), shop.id());
        return issueSession(user, shop.id(), shop.subdomain());
    }

    @Override
    public void logout(String authHeader) {
        if (authHeader == null || !authHeader.startsWith(AppConstants.BEARER_PREFIX)) {
            log.warn("Logout request without valid Bearer Authorization header");
            return;
        }

        String accessToken = authHeader.substring(AppConstants.BEARER_PREFIX.length()).trim();

        if (jwtTokenProvider.validateToken(accessToken)) {
            long remainingMs = jwtTokenProvider.getRemainingExpirationMs(accessToken);
            if (remainingMs > 0) {
                // Đưa accessToken vào Redis Blacklist với TTL bằng thời gian hết hạn còn lại
                stringRedisTemplate.opsForValue().set(
                        REDIS_PREFIX_BLACKLIST + accessToken,
                        "revoked",
                        remainingMs,
                        TimeUnit.MILLISECONDS
                );
                log.info("Blacklisted access token in Redis with TTL: {} ms", remainingMs);
            }

            // Xóa mọi Refresh Token của user (mọi phiên cửa hàng)
            Long userId = jwtTokenProvider.getUserId(accessToken);
            if (userId != null) {
                refreshTokens().revokeAll(userId);
                log.info("Deleted active refresh tokens for user id: {}", userId);
            }
        }

        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    @Override
    @Transactional
    public void changePassword(Long userId, ChangePasswordRequest request) {
        if (userId == null) {
            throw new BusinessException("Chưa đăng nhập hoặc phiên làm việc đã hết hạn", HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
        }
        if (!request.getNewPassword().equals(request.getConfirmPassword())) {
            throw new BusinessException("Mật khẩu xác nhận không khớp với mật khẩu mới", HttpStatus.BAD_REQUEST, "PASSWORD_MISMATCH");
        }
        if (request.getNewPassword().equals(request.getCurrentPassword())) {
            throw new BusinessException("Mật khẩu mới không được trùng với mật khẩu hiện tại", HttpStatus.BAD_REQUEST, "PASSWORD_SAME_AS_CURRENT");
        }

        setRlsContext("app.auth_user_id", userId.toString());
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Người dùng không tồn tại"));

        if (!passwordEncoder.matches(request.getCurrentPassword(), user.getPasswordHash())) {
            throw new BusinessException("Mật khẩu hiện tại không chính xác", HttpStatus.BAD_REQUEST, "INVALID_CURRENT_PASSWORD");
        }

        user.setPasswordHash(passwordEncoder.encode(request.getNewPassword()));
        userRepository.save(user);
        log.info("Successfully changed password for user ID: {}", userId);

        // Thu hồi mọi refresh token cũ
        refreshTokens().revokeAll(userId);
    }

    @Override
    @Transactional
    public void forgotPassword(String email) {
        if (email == null || email.trim().isEmpty()) {
            return;
        }
        String normalizedEmail = email.trim().toLowerCase(Locale.ROOT);
        setRlsContext("app.auth_email", normalizedEmail);
        // FR-005: không tiết lộ email có tồn tại hay không vì lý do bảo mật
        userRepository.findByEmail(normalizedEmail).ifPresent(user -> {
            PasswordResetToken resetToken = new PasswordResetToken();
            resetToken.setUserId(user.getId());
            resetToken.setToken(UUID.randomUUID().toString());
            resetToken.setExpiresAt(Instant.now().plus(RESET_TOKEN_TTL_MINUTES, ChronoUnit.MINUTES));
            resetTokenRepository.save(resetToken);

            log.info("Generated password reset token for user id: {}", user.getId());
            emailService.sendPasswordResetEmail(user.getEmail(), resetToken.getToken());
        });
    }

    @Override
    @Transactional
    public void resetPassword(String token, String newPassword) {
        setRlsContext("app.reset_token", token);
        PasswordResetToken resetToken = resetTokenRepository.findByTokenAndUsedFalse(token)
                .orElseThrow(() -> new BusinessException("Token không hợp lệ hoặc đã được sử dụng"));

        if (resetToken.getExpiresAt().isBefore(Instant.now())) {
            throw new BusinessException("Token đặt lại mật khẩu đã hết hạn");
        }

        setRlsContext("app.auth_user_id", resetToken.getUserId().toString());
        User user = userRepository.findById(resetToken.getUserId())
                .orElseThrow(() -> new BusinessException("Người dùng không tồn tại"));

        user.setPasswordHash(passwordEncoder.encode(newPassword)); // FR-006: hash mật khẩu trước khi lưu
        userRepository.save(user);

        resetToken.setUsed(true);
        resetTokenRepository.save(resetToken);
        log.info("Successfully reset password for user id: {}", user.getId());

        // Xóa mọi refresh token cũ
        refreshTokens().revokeAll(user.getId());
    }

    @Override
    @Transactional
    public void evictTenantSessions(Long tenantId) {
        if (tenantId == null) {
            return;
        }
        log.info("Evicting all sessions and refresh tokens for tenant: {}", tenantId);

        // 1. Ghi cờ auth:tenant_locked:<tenantId> lên Redis không đặt TTL để tránh ghi đè trạng thái khóa vĩnh viễn từ tenant-service
        stringRedisTemplate.opsForValue().set(
                AppConstants.REDIS_PREFIX_TENANT_LOCKED + tenantId,
                "LOCKED"
        );

        // 2. Thu hồi toàn bộ Refresh Tokens và trạng thái phiên truy cập của mọi người dùng thuộc Tenant đó
        setRlsContext("app.user_role", "super_admin");
        var users = userRepository.findByTenantId(tenantId);
        // Khách hàng toàn cục không thuộc tenant nên không bị liệt kê ở đây; token của họ mang tenant bị khóa
        // và bị JwtAuthenticationFilter chặn bằng cờ auth:tenant_locked:<id>.
        for (User user : users) {
            refreshTokens().revokeAll(user.getId());
            stringRedisTemplate.delete(UserAccessState.key(user.getId()));
        }
        log.info("Successfully evicted sessions for {} users belonging to tenant: {}", users.size(), tenantId);
    }

    private AuthResponse issueSession(User user, Long sessionTenantId, String sessionSubdomain) {
        publishAccessState(user);
        String accessToken = jwtTokenProvider.generateToken(
                user.getId(), user.getRole().name(), sessionTenantId, sessionSubdomain, user.getTokenVersion());
        String refreshToken = refreshTokens().issue(user.getId(), sessionTenantId, isCustomer(user), refreshExpirationMs);

        AuthResponse.UserInfo userInfo = AuthResponse.UserInfo.builder()
                .id(user.getId())
                .email(user.getEmail())
                .fullName(user.getFullName())
                .phone(user.getPhone())
                .avatar(user.getAvatar())
                .role(user.getRole().name())
                .tenantId(sessionTenantId)
                .subdomain(sessionSubdomain)
                .build();

        return AuthResponse.builder()
                .accessToken(accessToken)
                .refreshToken(refreshToken)
                .tokenType("Bearer")
                .expiresIn(expirationMs / 1000)
                .userInfo(userInfo)
                .build();
    }

    private RefreshTokenStore refreshTokens() {
        return new RefreshTokenStore(stringRedisTemplate);
    }

    private static String registeredPhone(String phone, User.UserRole role) {
        if (phone == null || phone.isBlank()) {
            return null;
        }
        return role == User.UserRole.CUSTOMER ? com.smartomni.auth.service.PhoneNumbers.normalize(phone) : phone.trim();
    }

    private static boolean isCustomer(User user) {
        return user.getRole() == User.UserRole.CUSTOMER;
    }

    /**
     * Shop the request comes from. The subdomain resolved from the trusted gateway header / Host
     * (put in TenantContext by AuthController) wins over the body value, which is only a fallback for
     * local runs without nginx and for mobile.
     */
    private static String requestedSubdomain(String bodySubdomain) {
        String fromHost = normalizeSubdomain(TenantContext.getCurrentSubdomain());
        return fromHost != null ? fromHost : normalizeSubdomain(bodySubdomain);
    }

    private static String normalizeSubdomain(String subdomain) {
        if (subdomain == null || subdomain.trim().isEmpty()) {
            return null;
        }
        return subdomain.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * Looks up the target shop by subdomain, else by tenant id. Empty when neither is given.
     * Throws STORE_NOT_FOUND / TENANT_LOCKED. Caller must have set the super_admin RLS context.
     */
    private Optional<TenantLookup> resolveTargetTenant(String subdomain, Long tenantId) {
        TenantLookup tenant;
        if (subdomain != null) {
            tenant = tenantLookupRepository.findBySubdomain(subdomain)
                    .orElseThrow(() -> new BusinessException(
                            "Không tìm thấy cửa hàng với subdomain: " + subdomain,
                            HttpStatus.NOT_FOUND, "STORE_NOT_FOUND"));
        } else if (tenantId != null) {
            tenant = tenantLookupRepository.findById(tenantId)
                    .orElseThrow(() -> new BusinessException(
                            "Không tìm thấy cửa hàng với id: " + tenantId,
                            HttpStatus.NOT_FOUND, "STORE_NOT_FOUND"));
        } else {
            return Optional.empty();
        }
        if (tenant.isLocked()) {
            String reason = tenant.lockedReason() != null ? tenant.lockedReason() : "Vui lòng liên hệ bộ phận hỗ trợ";
            throw new BusinessException("Tổ chức/Tenant '" + tenant.name() + "' đã bị khóa. Lý do: " + reason,
                    HttpStatus.FORBIDDEN, "TENANT_LOCKED");
        }
        return Optional.of(tenant);
    }

    /** The customer's only shop, when they joined exactly one (e.g. every account migrated by V37). */
    private Optional<TenantLookup> singleMembershipShop(Long customerId) {
        List<Long> tenantIds = customerMembershipRepository.findTenantIds(customerId);
        if (tenantIds.size() != 1) {
            return Optional.empty();
        }
        return resolveTargetTenant(null, tenantIds.get(0));
    }

    /**
     * Shop of a refresh token issued before shop-scoped sessions (value holds only the user id):
     * (a) the request's shop when the customer is a member, (b) the only shop they joined, (c) none.
     */
    private Long legacyCustomerSessionTenant(Long customerId, String bodySubdomain) {
        String subdomain = requestedSubdomain(bodySubdomain);
        if (subdomain != null) {
            Optional<TenantLookup> requested = tenantLookupRepository.findBySubdomain(subdomain);
            if (requested.isPresent() && customerMembershipRepository.isMember(requested.get().id(), customerId)) {
                return requested.get().id();
            }
        }
        List<Long> tenantIds = customerMembershipRepository.findTenantIds(customerId);
        return tenantIds.size() == 1 ? tenantIds.get(0) : null;
    }

    private void setRlsContext(String name, String value) {
        if (entityManager != null && TransactionSynchronizationManager.isActualTransactionActive()) {
            RlsSession.set(entityManager, name, value);
        }
    }

    private void publishAccessState(User user) {
        if (!UserAccessState.publishActive(stringRedisTemplate, user.getId(), user.getTokenVersion())) {
            throw new InvalidTokenException("Phiên đăng nhập đã bị thu hồi");
        }
    }

    private User.UserRole resolveSelfRegisterRole(String rawRole) {
        if (rawRole == null || rawRole.trim().isEmpty()) {
            return User.UserRole.CUSTOMER;
        }
        String normalized = rawRole.trim().toUpperCase(Locale.ROOT);
        if ("CUSTOMER".equals(normalized)) {
            return User.UserRole.CUSTOMER;
        }
        if ("MANAGER".equals(normalized)) {
            return User.UserRole.MANAGER;
        }
        throw new BusinessException(
                "Vai trò đăng ký không hợp lệ. Chỉ cho phép CUSTOMER hoặc MANAGER",
                HttpStatus.BAD_REQUEST,
                "INVALID_ROLE");
    }
}
