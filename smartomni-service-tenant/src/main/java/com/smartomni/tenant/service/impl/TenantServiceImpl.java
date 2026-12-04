package com.smartomni.tenant.service.impl;

import com.smartomni.common.exception.BusinessException;
import com.smartomni.common.exception.ResourceNotFoundException;
import com.smartomni.common.persistence.RlsSession;
import com.smartomni.common.tenant.TenantContext;
import com.smartomni.common.tenant.TenantProperties;
import com.smartomni.tenant.client.AuthInternalClient;
import com.smartomni.tenant.dto.PublicTenantStorefrontResponse;
import com.smartomni.tenant.dto.StorefrontConfigRequest;
import com.smartomni.tenant.dto.SubdomainCheckResponse;
import com.smartomni.tenant.dto.TenantAdminSummaryResponse;
import com.smartomni.tenant.dto.TenantOnboardingRequest;
import com.smartomni.tenant.dto.TenantProfileResponse;
import com.smartomni.tenant.entity.PlanFeatureFlag;
import com.smartomni.tenant.entity.ResourceUsage;
import com.smartomni.tenant.entity.SubscriptionPlan;
import com.smartomni.tenant.entity.Tenant;
import com.smartomni.tenant.entity.TenantUser;
import com.smartomni.tenant.repository.PlanFeatureFlagRepository;
import com.smartomni.tenant.repository.ResourceUsageRepository;
import com.smartomni.tenant.repository.SubscriptionPlanRepository;
import com.smartomni.tenant.repository.TenantRepository;
import com.smartomni.tenant.repository.UserRepository;
import com.smartomni.tenant.service.TenantService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Implementation of TenantService (TEN-01.1, UC-17, UC-19, UC-25).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TenantServiceImpl implements TenantService {

    private final TenantRepository tenantRepository;
    private final UserRepository userRepository;
    private final SubscriptionPlanRepository subscriptionPlanRepository;
    private final PlanFeatureFlagRepository featureFlagRepository;
    private final PasswordEncoder passwordEncoder;
    private final org.springframework.data.redis.core.StringRedisTemplate stringRedisTemplate;
    private final TenantProperties tenantProperties;

    @Autowired(required = false)
    private ResourceUsageRepository resourceUsageRepository;

    @Autowired(required = false)
    private AuthInternalClient authInternalClient;

    @PersistenceContext
    private EntityManager entityManager;

    @Value("${app.domain-pattern:https://{slug}.smartomni.vn}")
    private String domainPattern = "https://{slug}.smartomni.vn";

    // In-memory persistent cache for tenant storefront configurations
    private final Map<Long, StorefrontConfigRequest> storefrontConfigMap = new ConcurrentHashMap<>();
    // In-memory cache for tenant contact details
    private final Map<Long, String> contactEmailMap = new ConcurrentHashMap<>();
    private final Map<Long, String> contactPhoneMap = new ConcurrentHashMap<>();

    @Override
    public SubdomainCheckResponse checkSubdomain(String subdomain) {
        if (subdomain == null || subdomain.trim().isEmpty()) {
            return SubdomainCheckResponse.builder()
                    .subdomain(subdomain)
                    .available(false)
                    .message("Subdomain không được để trống")
                    .build();
        }

        String clean = subdomain.trim().toLowerCase();
        if (clean.length() < 3 || clean.length() > 30) {
            return SubdomainCheckResponse.builder()
                    .subdomain(clean)
                    .available(false)
                    .message("Độ dài subdomain phải từ 3 đến 30 ký tự")
                    .build();
        }

        if (!clean.matches("^[a-z0-9-]+$")) {
            return SubdomainCheckResponse.builder()
                    .subdomain(clean)
                    .available(false)
                    .message("Subdomain chỉ chứa ký tự chữ thường, số và dấu gạch ngang")
                    .build();
        }

        Set<String> reservedKeywords = (tenantProperties != null && tenantProperties.getReservedSubdomains() != null)
                ? tenantProperties.getReservedSubdomains()
                : Set.of("admin", "api", "auth", "app", "www", "static", "mail");

        for (String keyword : reservedKeywords) {
            if (clean.contains(keyword)) {
                return SubdomainCheckResponse.builder()
                        .subdomain(clean)
                        .available(false)
                        .message("Subdomain chứa từ khóa cấm của hệ thống: " + keyword)
                        .build();
            }
        }

        if (tenantRepository.existsBySubdomain(clean)) {
            return SubdomainCheckResponse.builder()
                    .subdomain(clean)
                    .available(false)
                    .message("Subdomain đã được sử dụng")
                    .build();
        }

        return SubdomainCheckResponse.builder()
                .subdomain(clean)
                .available(true)
                .message("Subdomain khả dụng")
                .build();
    }

    @Override
    @Transactional
    public TenantProfileResponse onboardTenant(TenantOnboardingRequest request) {
        // /api/v1/tenants/onboarding nằm trong PublicEndpointPaths (bỏ qua TenantFilter)
        // nên cần thiết lập tạm thời RLS context super_admin bên trong transaction.
        setRlsContext("app.user_role", "super_admin");

        String rawRole = request.getRoleChoice();
        String roleChoice = (rawRole != null && !rawRole.isBlank()) ? rawRole.trim().toUpperCase() : "TENANT_ADMIN";
        if (roleChoice.startsWith("ROLE_")) {
            roleChoice = roleChoice.substring(5);
        }

        if (!"MANAGER".equals(roleChoice) && !"TENANT_ADMIN".equals(roleChoice)) {
            throw new BusinessException("Role không hợp lệ. Chỉ cho phép MANAGER hoặc TENANT_ADMIN",
                    HttpStatus.BAD_REQUEST, "INVALID_ROLE");
        }
        boolean isManager = "MANAGER".equals(roleChoice);

        if (isManager) {
            // Luồng Onboarding cho MANAGER: kiểm tra Tenant đã tồn tại và liên kết tài khoản Manager vào Tenant đó ở trạng thái chờ kích hoạt / gán quyền
            if (request.getSubdomain() == null || request.getSubdomain().trim().isEmpty()) {
                throw new BusinessException("Subdomain không được để trống", HttpStatus.BAD_REQUEST, "INVALID_INPUT");
            }
            String cleanSubdomain = request.getSubdomain().trim().toLowerCase();
            Tenant tenant = tenantRepository.findBySubdomain(cleanSubdomain)
                    .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy tenant với subdomain: " + cleanSubdomain));

            if (tenant.getStatus() == Tenant.TenantStatus.LOCKED) {
                throw new BusinessException("Tổ chức/Tenant '" + tenant.getName() + "' đã bị khóa", HttpStatus.FORBIDDEN, "TENANT_LOCKED");
            }

            String managerEmail = request.getEmail();
            if (managerEmail == null || managerEmail.trim().isEmpty()) {
                throw new BusinessException("Email không được để trống", HttpStatus.BAD_REQUEST, "INVALID_INPUT");
            }
            managerEmail = managerEmail.trim().toLowerCase();

            if (userRepository.findByEmail(managerEmail).isPresent()) {
                throw new BusinessException("Email đã tồn tại trong hệ thống", HttpStatus.CONFLICT, "EMAIL_ALREADY_EXISTS");
            }

            String rawPassword = (request.getPassword() != null && !request.getPassword().isBlank())
                    ? request.getPassword()
                    : UUID.randomUUID().toString();

            String fullName = (request.getFullName() != null && !request.getFullName().isBlank())
                    ? request.getFullName()
                    : "Manager User";

            TenantUser managerUser = TenantUser.builder()
                    .email(managerEmail)
                    .passwordHash(passwordEncoder.encode(rawPassword))
                    .fullName(fullName)
                    .phone(request.getPhone())
                    .role(TenantUser.UserRole.MANAGER)
                    .status(TenantUser.UserStatus.DISABLED) // Trạng thái chờ kích hoạt / gán quyền
                    .failedLoginAttempts(0)
                    .build();
            managerUser.setTenantId(tenant.getId());
            managerUser = userRepository.save(managerUser);

            TenantProfileResponse response = buildProfileResponse(tenant);
            response.setAdminUserId(managerUser.getId());
            response.setAdminEmail(managerUser.getEmail());
            response.setAdminFullName(managerUser.getFullName());
            return response;
        }

        // Luồng Onboarding cho TENANT_ADMIN: Khởi tạo mới Tenant + Tạo tài khoản User gán Role TENANT_ADMIN trong cùng 1 @Transactional
        SubdomainCheckResponse check = checkSubdomain(request.getSubdomain());
        if (!check.isAvailable()) {
            throw new BusinessException(check.getMessage());
        }

        String adminEmail = request.getAdminEmail();
        if (adminEmail == null || adminEmail.trim().isEmpty()) {
            throw new BusinessException("Email quản trị viên không được để trống", HttpStatus.BAD_REQUEST, "INVALID_INPUT");
        }
        adminEmail = adminEmail.trim().toLowerCase();

        // 2. Duplicate Check: kiểm tra email admin đã tồn tại trong hệ thống chưa (trả về 409 Conflict nếu đã tồn tại)
        if (userRepository.findByEmail(adminEmail).isPresent()) {
            throw new BusinessException("Email quản trị viên đã tồn tại trong hệ thống", HttpStatus.CONFLICT, "EMAIL_ALREADY_EXISTS");
        }

        String planTypeStr = request.getPlanType() != null ? request.getPlanType().trim().toUpperCase() : "FREE";
        boolean isPro = "PRO".equals(planTypeStr);
        String normalizedPlanName = isPro ? "PRO" : "FREE";

        // Đọc gói dịch vụ đã được seed sẵn từ DB (V18 migration), không tự ý INSERT vào subscription_plans
        SubscriptionPlan plan = subscriptionPlanRepository.findByName(normalizedPlanName)
                .or(() -> subscriptionPlanRepository.findByName(isPro ? "Pro" : "Free"))
                .orElseThrow(() -> new BusinessException(
                        "Gói dịch vụ " + normalizedPlanName + " chưa được khởi tạo trong hệ thống",
                        HttpStatus.INTERNAL_SERVER_ERROR,
                        "SUBSCRIPTION_PLAN_NOT_FOUND"));

        // Set Plan Feature Flags: AI Features enabled for PRO, disabled for FREE
        featureFlagRepository.findByPlanIdAndFeatureKey(plan.getId(), "ai_features")
                .orElseGet(() -> {
                    PlanFeatureFlag flag = new PlanFeatureFlag();
                    flag.setPlanId(plan.getId());
                    flag.setFeatureKey("ai_features");
                    flag.setEnabled(isPro);
                    return featureFlagRepository.save(flag);
                });

        String company = request.getCompanyName() != null && !request.getCompanyName().isBlank()
                ? request.getCompanyName()
                : request.getSubdomain();

        Tenant tenant = new Tenant();
        tenant.setName(company);
        tenant.setSubdomain(request.getSubdomain().trim().toLowerCase());
        tenant.setStatus(Tenant.TenantStatus.ACTIVE);
        tenant.setPlanId(plan.getId());
        tenant.setTenantId(UUID.randomUUID().toString());
        tenant.setContactEmail(request.getContactEmail() != null ? request.getContactEmail() : adminEmail);
        tenant.setContactPhone(request.getContactPhone());
        tenant.setPlanType(normalizedPlanName);
        tenant.setStoreName(company);
        tenant.setMaxMarketplaceConnections(isPro ? Integer.MAX_VALUE : 1);
        tenant.setMaxSkus(isPro ? Integer.MAX_VALUE : 100);
        tenant.setAiFeaturesEnabled(isPro);

        tenant = tenantRepository.save(tenant);

        // 1. Tạo đồng thời tài khoản User với role TENANT_ADMIN gắn liền với TenantId mới tạo
        String rawPassword = (request.getAdminPassword() != null && !request.getAdminPassword().isBlank())
                ? request.getAdminPassword()
                : UUID.randomUUID().toString();

        String adminFullName = (request.getAdminFullName() != null && !request.getAdminFullName().isBlank())
                ? request.getAdminFullName()
                : company + " Admin";

        TenantUser adminUser = TenantUser.builder()
                .email(adminEmail)
                .passwordHash(passwordEncoder.encode(rawPassword))
                .fullName(adminFullName)
                .phone(request.getContactPhone())
                .role(TenantUser.UserRole.TENANT_ADMIN)
                .status(TenantUser.UserStatus.ACTIVE)
                .failedLoginAttempts(0)
                .build();
        adminUser.setTenantId(tenant.getId());

        adminUser = userRepository.save(adminUser);

        if (tenant.getContactEmail() != null) {
            contactEmailMap.put(tenant.getId(), tenant.getContactEmail());
        }
        if (request.getContactPhone() != null) {
            contactPhoneMap.put(tenant.getId(), request.getContactPhone());
        }

        StorefrontConfigRequest defaultStorefront = StorefrontConfigRequest.builder()
                .storeName(company)
                .supportPhone(request.getContactPhone())
                .build();
        storefrontConfigMap.put(tenant.getId(), defaultStorefront);

        TenantProfileResponse response = buildProfileResponse(tenant);
        response.setAdminUserId(adminUser.getId());
        response.setAdminEmail(adminUser.getEmail());
        response.setAdminFullName(adminUser.getFullName());
        return response;
    }

    @Override
    public TenantProfileResponse getCurrentTenantProfile() {
        Long tenantId = TenantContext.getTenantId();
        if (tenantId == null) {
            throw new BusinessException("Không tìm thấy thông tin tenant trong context");
        }
        return getTenantProfile(tenantId);
    }

    @Override
    public TenantProfileResponse getTenantProfile(Long tenantId) {
        Tenant tenant = getTenantOrThrow(tenantId);
        return buildProfileResponse(tenant);
    }

    @Override
    @Transactional
    public TenantProfileResponse updateStorefront(Long tenantId, StorefrontConfigRequest request) {
        Tenant tenant = getTenantOrThrow(tenantId);

        tenant.setStoreName(request.getStoreName());
        tenant.setLogoUrl(request.getLogoUrl());
        tenant.setBannerUrl(request.getBannerUrl());
        tenant.setPrimaryColor(request.getPrimaryColor());
        tenant.setSupportPhone(request.getSupportPhone());
        tenant.setAddress(request.getAddress());

        storefrontConfigMap.put(tenantId, request);
        tenantRepository.save(tenant);

        return buildProfileResponse(tenant);
    }

    @Override
    public Page<Tenant> searchTenants(String keyword, Pageable pageable) {
        String kw = keyword == null ? "" : keyword;
        return tenantRepository.findByNameContainingIgnoreCaseOrSubdomainContainingIgnoreCase(kw, kw, pageable);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<TenantAdminSummaryResponse> searchTenantsForAdmin(String keyword, String status, Long planId, Pageable pageable) {
        Tenant.TenantStatus statusFilter = parseTenantStatus(status);
        String trimmedKeyword = (keyword != null && !keyword.isBlank()) ? keyword.trim().toLowerCase(Locale.ROOT) : null;

        Specification<Tenant> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (trimmedKeyword != null) {
                String pattern = "%" + trimmedKeyword + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(root.get("name")), pattern),
                        cb.like(cb.lower(root.get("subdomain")), pattern)
                ));
            }
            if (statusFilter != null) {
                predicates.add(cb.equal(root.get("status"), statusFilter));
            }
            if (planId != null) {
                predicates.add(cb.equal(root.get("planId"), planId));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };

        Page<Tenant> tenantPage = tenantRepository.findAll(spec, pageable);
        List<Tenant> tenants = tenantPage.getContent();
        if (tenants.isEmpty()) {
            return new PageImpl<>(Collections.emptyList(), pageable, tenantPage.getTotalElements());
        }

        List<Long> tenantIds = tenants.stream().map(Tenant::getId).filter(Objects::nonNull).toList();
        Set<Long> planIds = tenants.stream().map(Tenant::getPlanId).filter(Objects::nonNull).collect(Collectors.toSet());

        Map<Long, String> planNameMap = planIds.isEmpty()
                ? Collections.emptyMap()
                : subscriptionPlanRepository.findAllById(planIds).stream()
                .collect(Collectors.toMap(SubscriptionPlan::getId, SubscriptionPlan::getName, (a, b) -> a));

        Map<Long, ResourceUsage> usageMap = (resourceUsageRepository == null || tenantIds.isEmpty())
                ? Collections.emptyMap()
                : resourceUsageRepository.findByTenantIdIn(tenantIds).stream()
                .collect(Collectors.toMap(ResourceUsage::getTenantId, Function.identity(), (a, b) -> a));

        Map<Long, Long> orderCountMap = new HashMap<>();
        if (!tenantIds.isEmpty()) {
            try {
                List<Object[]> rows = tenantRepository.countOrdersByTenantIds(tenantIds);
                if (rows != null) {
                    for (Object[] row : rows) {
                        if (row != null && row.length >= 2 && row[0] != null && row[1] != null) {
                            orderCountMap.put(((Number) row[0]).longValue(), ((Number) row[1]).longValue());
                        }
                    }
                }
            } catch (Exception ex) {
                log.warn("Could not aggregate order counts for tenants {}: {}", tenantIds, ex.getMessage());
            }
        }

        List<TenantAdminSummaryResponse> summaries = tenants.stream().map(tenant -> {
            ResourceUsage usage = usageMap.get(tenant.getId());
            int skuCount = (usage != null && usage.getSkuCount() != null) ? usage.getSkuCount() : 0;
            int marketplaceCount = (usage != null && usage.getMarketplaceConnectionsCount() != null)
                    ? usage.getMarketplaceConnectionsCount() : 0;
            int storageUsedMb = (usage != null && usage.getStorageUsedMb() != null) ? usage.getStorageUsedMb() : 0;
            long orderCount = orderCountMap.getOrDefault(tenant.getId(), 0L);
            String planName = tenant.getPlanId() != null ? planNameMap.get(tenant.getPlanId()) : null;

            return TenantAdminSummaryResponse.builder()
                    .id(tenant.getId())
                    .name(tenant.getName())
                    .subdomain(tenant.getSubdomain())
                    .status(tenant.getStatus() != null ? tenant.getStatus().name() : Tenant.TenantStatus.ACTIVE.name())
                    .planId(tenant.getPlanId())
                    .planName(planName)
                    .skuCount(skuCount)
                    .orderCount(orderCount)
                    .marketplaceConnectionsCount(marketplaceCount)
                    .storageUsedMb(storageUsedMb)
                    .lockedReason(tenant.getLockedReason())
                    .lockedAt(tenant.getLockedAt())
                    .createdAt(tenant.getCreatedAt())
                    .build();
        }).toList();

        return new PageImpl<>(summaries, pageable, tenantPage.getTotalElements());
    }

    private Tenant.TenantStatus parseTenantStatus(String rawStatus) {
        if (rawStatus == null || rawStatus.isBlank()) {
            return null;
        }
        String normalized = rawStatus.trim().toUpperCase(Locale.ROOT);
        if ("INACTIVE".equals(normalized)) {
            return Tenant.TenantStatus.LOCKED;
        }
        try {
            return Tenant.TenantStatus.valueOf(normalized);
        } catch (IllegalArgumentException ex) {
            throw new BusinessException("Trạng thái Tenant không hợp lệ (chỉ chấp nhận ACTIVE hoặc LOCKED)",
                    HttpStatus.BAD_REQUEST, "INVALID_TENANT_STATUS");
        }
    }

    @Override
    @Transactional
    public void lockTenant(Long tenantId, String reason, Long lockedByUserId) {
        Tenant tenant = getTenantOrThrow(tenantId);
        tenant.setStatus(Tenant.TenantStatus.LOCKED);
        tenant.setLockedReason(reason);
        tenant.setLockedBy(lockedByUserId);
        tenant.setLockedAt(Instant.now());
        tenantRepository.save(tenant);

        // Ghi cờ auth:tenant_locked:<tenantId> lên Redis không TTL để lập tức vô hiệu hóa mọi phiên truy cập của Tenant
        if (stringRedisTemplate != null) {
            stringRedisTemplate.opsForValue().set(
                    com.smartomni.common.constant.AppConstants.REDIS_PREFIX_TENANT_LOCKED + tenantId,
                    "LOCKED"
            );
        }

        // UC-26: Gọi internal API sang auth-service để thu hồi refresh token & phiên đang hoạt động (không làm rollback nếu auth-service tạm lỗi)
        if (authInternalClient != null) {
            try {
                authInternalClient.evictTenantSessions(tenantId);
            } catch (Exception ex) {
                log.warn("Unexpected error invoking auth-service session eviction for tenantId={}: {}",
                        tenantId, ex.getMessage());
            }
        }
    }

    @Override
    @Transactional
    public void unlockTenant(Long tenantId) {
        Tenant tenant = getTenantOrThrow(tenantId);
        tenant.setStatus(Tenant.TenantStatus.ACTIVE);
        tenant.setLockedReason(null);
        tenant.setLockedBy(null);
        tenant.setLockedAt(null);
        tenantRepository.save(tenant);

        // Xóa cờ auth:tenant_locked:<tenantId> khỏi Redis
        if (stringRedisTemplate != null) {
            stringRedisTemplate.delete(com.smartomni.common.constant.AppConstants.REDIS_PREFIX_TENANT_LOCKED + tenantId);
        }
    }

    @Override
    public Tenant getTenantOrThrow(Long tenantId) {
        return tenantRepository.findById(tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Tenant không tồn tại: " + tenantId));
    }

    @Override
    public boolean isTenantActive(Long tenantId) {
        return tenantRepository.findById(tenantId)
                .map(t -> t.getStatus() == Tenant.TenantStatus.ACTIVE)
                .orElse(false);
    }

    private TenantProfileResponse buildProfileResponse(Tenant tenant) {
        String planName = tenant.getPlanType() != null ? tenant.getPlanType().toUpperCase() : "FREE";
        int maxShops = "PRO".equalsIgnoreCase(planName) ? Integer.MAX_VALUE : 1;
        int maxSkus = "PRO".equalsIgnoreCase(planName) ? Integer.MAX_VALUE : 100;
        boolean aiEnabled = "PRO".equalsIgnoreCase(planName);

        if (tenant.getPlanId() != null) {
            SubscriptionPlan plan = subscriptionPlanRepository.findById(tenant.getPlanId()).orElse(null);
            if (plan != null) {
                if (plan.getName() != null) {
                    planName = plan.getName().toUpperCase();
                }
                if (plan.getMaxMarketplaceConnections() != null) {
                    maxShops = plan.getMaxMarketplaceConnections();
                }
                if (plan.getMaxSkus() != null) {
                    maxSkus = plan.getMaxSkus();
                }
            }
            aiEnabled = featureFlagRepository.findByPlanIdAndFeatureKey(tenant.getPlanId(), "ai_features")
                    .map(PlanFeatureFlag::isEnabled)
                    .orElse("PRO".equalsIgnoreCase(planName));
        }

        StorefrontConfigRequest storefrontConfig = storefrontConfigMap.get(tenant.getId());
        TenantProfileResponse.StorefrontConfigDto storefrontDto;
        if (storefrontConfig != null) {
            storefrontDto = TenantProfileResponse.StorefrontConfigDto.builder()
                    .storeName(storefrontConfig.getStoreName())
                    .logoUrl(storefrontConfig.getLogoUrl())
                    .bannerUrl(storefrontConfig.getBannerUrl())
                    .primaryColor(storefrontConfig.getPrimaryColor())
                    .supportPhone(storefrontConfig.getSupportPhone())
                    .address(storefrontConfig.getAddress())
                    .build();
        } else {
            storefrontDto = TenantProfileResponse.StorefrontConfigDto.builder()
                    .storeName(tenant.getStoreName() != null ? tenant.getStoreName() : tenant.getName())
                    .logoUrl(tenant.getLogoUrl())
                    .bannerUrl(tenant.getBannerUrl())
                    .primaryColor(tenant.getPrimaryColor())
                    .supportPhone(tenant.getSupportPhone())
                    .address(tenant.getAddress())
                    .build();
        }

        String contactEmail = tenant.getContactEmail() != null
                ? tenant.getContactEmail()
                : contactEmailMap.get(tenant.getId());
        String contactPhone = tenant.getContactPhone() != null
                ? tenant.getContactPhone()
                : contactPhoneMap.get(tenant.getId());

        TenantProfileResponse response = TenantProfileResponse.builder()
                .id(tenant.getId())
                .tenantId(tenant.getTenantId())
                .companyName(tenant.getName())
                .subdomain(tenant.getSubdomain())
                .tenantUrl(buildTenantUrl(tenant.getSubdomain()))
                .status(tenant.getStatus() != null ? tenant.getStatus().name() : "ACTIVE")
                .contactEmail(contactEmail)
                .contactPhone(contactPhone)
                .planType(planName)
                .features(TenantProfileResponse.PlanFeatureDto.builder()
                        .planName(planName)
                        .maxShops(maxShops)
                        .maxSkus(maxSkus)
                        .aiFeaturesEnabled(aiEnabled)
                        .build())
                .storefront(storefrontDto)
                .createdAt(tenant.getCreatedAt())
                .updatedAt(tenant.getUpdatedAt())
                .build();

        if (tenant.getId() != null) {
            userRepository.findFirstByTenantIdAndRoleOrderByCreatedAtAsc(tenant.getId(), TenantUser.UserRole.TENANT_ADMIN)
                    .ifPresent(u -> {
                        if (response.getAdminUserId() == null) {
                            response.setAdminUserId(u.getId());
                        }
                        if (response.getAdminEmail() == null) {
                            response.setAdminEmail(u.getEmail());
                        }
                        if (response.getAdminFullName() == null) {
                            response.setAdminFullName(u.getFullName());
                        }
                    });
        }

        return response;
    }

    @Override
    @Transactional(readOnly = true)
    public PublicTenantStorefrontResponse getPublicStorefrontProfile(String subdomain) {
        if (subdomain == null || subdomain.trim().isEmpty()) {
            throw new BusinessException("Subdomain không được để trống");
        }

        String clean = subdomain.trim().toLowerCase();
        setRlsContext("app.user_role", "super_admin");
        Tenant tenant = tenantRepository.findBySubdomain(clean)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy cửa hàng với subdomain: " + clean));

        if (tenant.getStatus() == Tenant.TenantStatus.LOCKED) {
            throw new BusinessException("Cửa hàng hiện đang tạm ngưng hoạt động");
        }

        StorefrontConfigRequest storefrontConfig = storefrontConfigMap.get(tenant.getId());
        String storeName = tenant.getStoreName() != null ? tenant.getStoreName() : tenant.getName();
        String logoUrl = tenant.getLogoUrl();
        String bannerUrl = tenant.getBannerUrl();
        String primaryColor = tenant.getPrimaryColor();
        String supportPhone = tenant.getSupportPhone();
        String address = tenant.getAddress();

        if (storefrontConfig != null) {
            if (storefrontConfig.getStoreName() != null && !storefrontConfig.getStoreName().isBlank()) {
                storeName = storefrontConfig.getStoreName();
            }
            if (storefrontConfig.getLogoUrl() != null) {
                logoUrl = storefrontConfig.getLogoUrl();
            }
            if (storefrontConfig.getBannerUrl() != null) {
                bannerUrl = storefrontConfig.getBannerUrl();
            }
            if (storefrontConfig.getPrimaryColor() != null) {
                primaryColor = storefrontConfig.getPrimaryColor();
            }
            if (storefrontConfig.getSupportPhone() != null) {
                supportPhone = storefrontConfig.getSupportPhone();
            }
            if (storefrontConfig.getAddress() != null) {
                address = storefrontConfig.getAddress();
            }
        }

        return PublicTenantStorefrontResponse.builder()
                .subdomain(tenant.getSubdomain())
                .storeName(storeName)
                .logoUrl(logoUrl)
                .bannerUrl(bannerUrl)
                .primaryColor(primaryColor)
                .supportPhone(supportPhone)
                .address(address)
                .status(tenant.getStatus() != null ? tenant.getStatus().name() : "ACTIVE")
                .build();
    }

    private String buildTenantUrl(String subdomain) {
        if (subdomain == null || subdomain.isBlank()) {
            return null;
        }
        String pattern = (domainPattern != null && !domainPattern.isBlank())
                ? domainPattern.trim()
                : "https://{slug}.smartomni.vn";
        String cleanSlug = subdomain.trim().toLowerCase();
        if (pattern.contains("{slug}")) {
            return pattern.replace("{slug}", cleanSlug);
        }
        return "https://" + cleanSlug + ".smartomni.vn";
    }

    private void setRlsContext(String name, String value) {
        if (entityManager != null && TransactionSynchronizationManager.isActualTransactionActive()) {
            RlsSession.set(entityManager, name, value);
        }
    }
}
