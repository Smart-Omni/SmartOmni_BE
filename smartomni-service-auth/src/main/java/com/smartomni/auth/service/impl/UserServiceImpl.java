package com.smartomni.auth.service.impl;

import com.smartomni.auth.dto.AdminUpdateUserRequest;
import com.smartomni.auth.dto.AssignRolesRequest;
import com.smartomni.auth.dto.CreateUserRequest;
import com.smartomni.auth.dto.PageResponse;
import com.smartomni.auth.dto.UpdateProfileRequest;
import com.smartomni.auth.dto.UpdateUserStatusRequest;
import com.smartomni.auth.dto.UserProfileResponse;
import com.smartomni.auth.entity.User;
import com.smartomni.auth.repository.TenantLookupRepository;
import com.smartomni.auth.repository.UserRepository;
import com.smartomni.auth.service.PhoneNumbers;
import com.smartomni.auth.service.UserService;
import com.smartomni.common.exception.BusinessException;
import com.smartomni.common.exception.ResourceNotFoundException;
import com.smartomni.common.persistence.RlsSession;
import com.smartomni.common.security.UserAccessState;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class UserServiceImpl implements UserService {

    private final UserRepository userRepository;
    private final TenantLookupRepository tenantLookupRepository;
    private final EntityManager entityManager;
    private final StringRedisTemplate stringRedisTemplate;

    @Override
    @Transactional(readOnly = true)
    public UserProfileResponse getCurrentUserProfile(Long userId) {
        if (userId == null) {
            throw new BusinessException("Chưa đăng nhập hoặc phiên đăng nhập không hợp lệ", HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
        }

        setRlsContext("app.auth_user_id", userId.toString());
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy thông tin người dùng với ID: " + userId));

        String subdomain = resolveSubdomain(user.getTenantId());
        return mapToProfileResponse(user, subdomain);
    }

    @Override
    @Transactional
    public UserProfileResponse updateCurrentUserProfile(Long userId, UpdateProfileRequest request) {
        if (userId == null) {
            throw new BusinessException("Chưa đăng nhập hoặc phiên đăng nhập không hợp lệ", HttpStatus.UNAUTHORIZED, "UNAUTHORIZED");
        }

        setRlsContext("app.auth_user_id", userId.toString());
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy thông tin người dùng với ID: " + userId));

        if (request.getFullName() != null) {
            user.setFullName(request.getFullName().trim());
        }
        if (request.getPhone() != null) {
            user.setPhone(user.getRole() == User.UserRole.CUSTOMER
                    ? PhoneNumbers.normalize(request.getPhone()) : request.getPhone().trim());
        }
        if (request.getAvatar() != null) {
            user.setAvatar(request.getAvatar().trim());
        }

        User updatedUser = userRepository.save(user);
        String subdomain = resolveSubdomain(updatedUser.getTenantId());
        return mapToProfileResponse(updatedUser, subdomain);
    }

    @Override
    @Transactional
    public UserProfileResponse markEmailVerified(Long userId) {
        setRlsContext("app.auth_user_id", userId.toString());
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy thông tin người dùng với ID: " + userId));
        if (user.getEmailVerifiedAt() == null) {
            user.setEmailVerifiedAt(Instant.now());
            user = userRepository.save(user);
        }
        return mapToProfileResponse(user, resolveSubdomain(user.getTenantId()));
    }

    private String resolveSubdomain(Long tenantId) {
        if (tenantId == null) {
            return null;
        }
        setRlsContext("app.user_role", "super_admin");
        return tenantLookupRepository.findById(tenantId)
                .map(TenantLookupRepository.TenantLookup::subdomain)
                .orElse(null);
    }

    private UserProfileResponse mapToProfileResponse(User user, String subdomain) {
        return UserProfileResponse.builder()
                .id(user.getId())
                .email(user.getEmail())
                .fullName(user.getFullName())
                .emailVerified(user.getEmailVerifiedAt() != null)
                .phone(user.getPhone())
                .avatar(user.getAvatar())
                .role(user.getRole() != null ? user.getRole().name() : null)
                .status(user.getStatus() != null ? user.getStatus().name() : null)
                .tenantId(user.getTenantId())
                .subdomain(subdomain)
                .createdAt(user.getCreatedAt())
                .updatedAt(user.getUpdatedAt())
                .build();
    }

    /** Parses an API role name; unknown values (including the removed MANAGER) are a 400, not a 500. */
    private User.UserRole parseRole(String rawRole) {
        if (rawRole == null || rawRole.isBlank()) {
            throw new BusinessException("Role không hợp lệ", HttpStatus.BAD_REQUEST, "INVALID_ROLE");
        }
        try {
            return User.UserRole.valueOf(rawRole.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new BusinessException("Role không hợp lệ", HttpStatus.BAD_REQUEST, "INVALID_ROLE");
        }
    }

    /** CUSTOMER accounts are global and self-registered; a shop cannot create one or turn a manager into one. */
    private static void rejectShopManagedCustomer(String callerRole, User.UserRole newRole) {
        if (newRole == User.UserRole.CUSTOMER && !"SUPER_ADMIN".equalsIgnoreCase(callerRole)) {
            throw new BusinessException("Khách hàng tự đăng ký tài khoản dùng chung, cửa hàng không tạo/gán vai trò CUSTOMER",
                    HttpStatus.BAD_REQUEST, "CUSTOMER_SELF_REGISTER");
        }
    }

    /**
     * Shop admins manage only managers of their own shop. CUSTOMER accounts are global (shared by every shop),
     * so only SUPER_ADMIN may change them; a shop sees its member customers read-only.
     */
    private static void requireManageableUser(User caller, String callerRole, User target, String message) {
        if ("SUPER_ADMIN".equalsIgnoreCase(callerRole)) {
            return;
        }
        if (target.getRole() == User.UserRole.CUSTOMER) {
            throw new BusinessException("Tài khoản khách hàng dùng chung mọi cửa hàng, cửa hàng không được thay đổi",
                    HttpStatus.FORBIDDEN, "CUSTOMER_GLOBAL_ACCOUNT");
        }
        if (caller.getTenantId() == null || !Objects.equals(caller.getTenantId(), target.getTenantId())) {
            throw new BusinessException(message, HttpStatus.FORBIDDEN, "FORBIDDEN");
        }
    }

    private void setRlsContext(String name, String value) {
        if (entityManager != null && TransactionSynchronizationManager.isActualTransactionActive()) {
            RlsSession.set(entityManager, name, value);
        }
    }

    // ======================== ADMIN APIs ========================

    @Override
    @Transactional
    public UserProfileResponse createUser(Long callerUserId, String callerRole, CreateUserRequest request) {
        // Resolve caller tenantId
        User caller = userRepository.findById(callerUserId)
                .orElseThrow(() -> new ResourceNotFoundException("Caller user not found"));
        Long tenantId = caller.getTenantId();

        // Validate role not SUPER_ADMIN
        User.UserRole newRole = parseRole(request.getRole());
        if (newRole == User.UserRole.SUPER_ADMIN) {
            throw new BusinessException("Không được tạo tài khoản SUPER_ADMIN", HttpStatus.FORBIDDEN, "FORBIDDEN");
        }
        rejectShopManagedCustomer(callerRole, newRole);

        // Check duplicate email within tenant
        if (userRepository.findByEmailAndTenantId(request.getEmail(), tenantId).isPresent()) {
            throw new BusinessException("Email đã tồn tại trong tenant", HttpStatus.CONFLICT, "EMAIL_EXISTS");
        }

        // Generate password if not provided
        String rawPassword = request.getPassword();
        if (rawPassword == null || rawPassword.isBlank()) {
            rawPassword = UUID.randomUUID().toString();
        }
        // Hash password
        String hashed = new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder()
                .encode(rawPassword);

        User newUser = User.builder()
                .email(request.getEmail())
                .fullName(request.getFullName())
                .phone(request.getPhone())
                .avatar(request.getAvatar())
                .role(newRole)
                .status(User.UserStatus.ACTIVE)
                .passwordHash(hashed)
                .build();
        newUser.setTenantId(tenantId);
        User saved = userRepository.save(newUser);
        String subdomain = resolveSubdomain(saved.getTenantId());
        return mapToProfileResponse(saved, subdomain);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<UserProfileResponse> listUsers(Long callerUserId, String callerRole,
                                                       String keyword, String status, String role,
                                                       int page, int size, String sortBy, String sortDir) {
        Long tenantId = null;
        if (!"SUPER_ADMIN".equalsIgnoreCase(callerRole)) {
            User caller = userRepository.findById(callerUserId)
                    .orElseThrow(() -> new ResourceNotFoundException("Caller user not found"));
            tenantId = caller.getTenantId();
        }

        String roleFilter = role == null || role.isBlank() ? null : parseRole(role).name();

        org.springframework.data.domain.Sort sort = org.springframework.data.domain.Sort.by(
                sortBy != null && !sortBy.isBlank() ? sortBy : "createdAt");
        sort = "desc".equalsIgnoreCase(sortDir) ? sort.descending() : sort.ascending();
        org.springframework.data.domain.Pageable pageable = org.springframework.data.domain.PageRequest.of(page, size, sort);

        org.springframework.data.domain.Page<User> userPage = userRepository.searchUsers(
                tenantId, keyword, status, roleFilter, pageable);

        java.util.List<UserProfileResponse> content = userPage
                .map(u -> mapToProfileResponse(u, resolveSubdomain(u.getTenantId())))
                .getContent();

        return PageResponse.<UserProfileResponse>builder()
                .content(content)
                .pageNumber(userPage.getNumber())
                .pageSize(userPage.getSize())
                .totalElements(userPage.getTotalElements())
                .totalPages(userPage.getTotalPages())
                .first(userPage.isFirst())
                .last(userPage.isLast())
                .hasNext(userPage.hasNext())
                .hasPrevious(userPage.hasPrevious())
                .build();
    }

    @Override
    @Transactional
    public UserProfileResponse adminUpdateUser(Long callerUserId, String callerRole, Long targetUserId,
                                               AdminUpdateUserRequest request) {
        User caller = userRepository.findById(callerUserId)
                .orElseThrow(() -> new ResourceNotFoundException("Caller user not found"));
        User target = userRepository.findById(targetUserId)
                .orElseThrow(() -> new ResourceNotFoundException("Target user not found"));

        // Tenant check
        requireManageableUser(caller, callerRole, target, "Không có quyền cập nhật người dùng này");

        if (request.getFullName() != null) {
            target.setFullName(request.getFullName().trim());
        }
        if (request.getPhone() != null) {
            target.setPhone(request.getPhone().trim());
        }
        if (request.getAvatar() != null) {
            target.setAvatar(request.getAvatar().trim());
        }
        if (request.getRole() != null) {
            User.UserRole newRole = parseRole(request.getRole());
            if (newRole == User.UserRole.SUPER_ADMIN) {
                throw new BusinessException("Không được cấp SUPER_ADMIN", HttpStatus.FORBIDDEN, "FORBIDDEN");
            }
            rejectShopManagedCustomer(callerRole, newRole);
            target.setRole(newRole);
        }

        User saved = userRepository.save(target);
        String subdomain = resolveSubdomain(saved.getTenantId());
        return mapToProfileResponse(saved, subdomain);
    }

    @Override
    @Transactional
    public UserProfileResponse updateUserStatus(Long callerUserId, String callerRole, Long targetUserId,
                                                UpdateUserStatusRequest request) {
        User caller = userRepository.findById(callerUserId)
                .orElseThrow(() -> new ResourceNotFoundException("Caller user not found"));
        User target = userRepository.findByIdForUpdate(targetUserId)
                .orElseThrow(() -> new ResourceNotFoundException("Target user not found"));

        requireManageableUser(caller, callerRole, target, "Không có quyền thay đổi trạng thái người dùng này");

        User.UserStatus newStatus;
        try {
            newStatus = User.UserStatus.valueOf(request.getStatus());
        } catch (Exception e) {
            throw new BusinessException("Trạng thái không hợp lệ", HttpStatus.BAD_REQUEST, "INVALID_STATUS");
        }
        if (target.getStatus() != newStatus) {
            long nextVersion = target.getTokenVersion() + 1;
            stringRedisTemplate.opsForValue().set(UserAccessState.key(targetUserId),
                    newStatus == User.UserStatus.ACTIVE
                            ? UserAccessState.active(nextVersion)
                            : UserAccessState.disabled(nextVersion));
            target.setTokenVersion(nextVersion);
        }
        target.setStatus(newStatus);
        User saved = userRepository.save(target);

        if (newStatus == User.UserStatus.DISABLED) {
            new UserRefreshTokenRevoker(stringRedisTemplate).revoke(targetUserId);
        }

        String subdomain = resolveSubdomain(saved.getTenantId());
        return mapToProfileResponse(saved, subdomain);
    }

    @Override
    @Transactional
    public UserProfileResponse assignRoles(Long callerUserId, String callerRole, Long targetUserId, AssignRolesRequest request) {
        User caller = userRepository.findById(callerUserId)
                .orElseThrow(() -> new ResourceNotFoundException("Caller user not found"));
        User target = userRepository.findByIdForUpdate(targetUserId)
                .orElseThrow(() -> new ResourceNotFoundException("Target user not found"));

        // Tenant check
        requireManageableUser(caller, callerRole, target, "Không có quyền gán role cho người dùng này");

        // Self-demotion check: admin cannot remove own ADMIN role
        if (callerUserId.equals(targetUserId) && !caller.getRole().name().equals(User.UserRole.SUPER_ADMIN.name())) {
            // If trying to assign a role that does not include current ADMIN
            if (request.getRoles() == null || request.getRoles().stream().noneMatch(r -> r.equalsIgnoreCase(caller.getRole().name()))) {
                throw new BusinessException("Không được tự hạ cấp role ADMIN của chính mình", HttpStatus.FORBIDDEN, "FORBIDDEN");
            }
        }

        // Validate roles list
        if (request.getRoles() == null || request.getRoles().isEmpty()) {
            throw new BusinessException("Danh sách role không được để trống", HttpStatus.BAD_REQUEST, "INVALID_ROLE");
        }
        // For now, only support single role assignment
        if (request.getRoles().size() != 1) {
            throw new BusinessException("Chỉ hỗ trợ gán một role duy nhất cho người dùng", HttpStatus.BAD_REQUEST, "INVALID_ROLE");
        }
        String roleStr = request.getRoles().get(0);
        User.UserRole newRole = parseRole(roleStr);
        if (newRole == User.UserRole.SUPER_ADMIN) {
            throw new BusinessException("Không được gán role SUPER_ADMIN", HttpStatus.FORBIDDEN, "FORBIDDEN");
        }
        rejectShopManagedCustomer(callerRole, newRole);
        long nextVersion = target.getTokenVersion() + 1;
        stringRedisTemplate.opsForValue().set(UserAccessState.key(targetUserId),
                UserAccessState.active(nextVersion));
        target.setTokenVersion(nextVersion);
        target.setRole(newRole);
        User saved = userRepository.save(target);

        new UserRefreshTokenRevoker(stringRedisTemplate).revoke(targetUserId);

        String subdomain = resolveSubdomain(saved.getTenantId());
        return mapToProfileResponse(saved, subdomain);
    }
}
