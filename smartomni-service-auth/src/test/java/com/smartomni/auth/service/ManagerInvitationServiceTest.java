package com.smartomni.auth.service;

import com.smartomni.auth.dto.AuthResponse;
import com.smartomni.auth.dto.CreateManagerInvitationRequest;
import com.smartomni.auth.dto.ManagerInvitationResponse;
import com.smartomni.auth.entity.ManagerInvitation;
import com.smartomni.auth.entity.ManagerInvitation.InvitationStatus;
import com.smartomni.auth.entity.User;
import com.smartomni.auth.repository.ManagerInvitationRepository;
import com.smartomni.auth.repository.TenantLookupRepository;
import com.smartomni.auth.repository.TenantLookupRepository.TenantLookup;
import com.smartomni.auth.repository.UserRepository;
import com.smartomni.auth.service.impl.ManagerInvitationServiceImpl;
import com.smartomni.common.exception.BusinessException;
import com.smartomni.common.security.JwtTokenProvider;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.HttpStatus;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ManagerInvitationServiceTest {

    @Mock
    private ManagerInvitationRepository managerInvitationRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private TenantLookupRepository tenantLookupRepository;

    @Mock
    private JwtTokenProvider jwtTokenProvider;

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @Mock
    private EntityManager entityManager;

    private ManagerInvitationServiceImpl service;

    private User managerUser;
    private TenantLookup sampleTenant;

    @BeforeEach
    void setUp() {
        lenient().when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        lenient().when(stringRedisTemplate.execute(
                org.mockito.ArgumentMatchers.<org.springframework.data.redis.core.script.RedisScript<Long>>any(),
                anyList(), anyString())).thenReturn(1L);

        service = new ManagerInvitationServiceImpl(
                managerInvitationRepository,
                userRepository,
                tenantLookupRepository,
                jwtTokenProvider,
                stringRedisTemplate,
                entityManager);

        managerUser = User.builder()
                .email("manager@smartomni.vn")
                .passwordHash("hashed")
                .fullName("Manager User")
                .role(User.UserRole.MANAGER)
                .status(User.UserStatus.ACTIVE)
                .build();
        managerUser.setId(20L);
        managerUser.setTenantId(null);

        sampleTenant = new TenantLookup(100L, "ABC Store", "abc", "active", null);
    }

    @Test
    @DisplayName("Tenant Admin gửi lời mời thành công -> 201 với thông tin cửa hàng")
    void createInvitation_Success() {
        CreateManagerInvitationRequest req = new CreateManagerInvitationRequest("manager@smartomni.vn", "MANAGER");
        when(userRepository.findByEmail("manager@smartomni.vn")).thenReturn(Optional.of(managerUser));
        when(managerInvitationRepository.existsByTenantIdAndInvitedEmailIgnoreCaseAndStatus(
                100L, "manager@smartomni.vn", InvitationStatus.PENDING)).thenReturn(false);
        when(tenantLookupRepository.findById(100L)).thenReturn(Optional.of(sampleTenant));
        when(managerInvitationRepository.save(any(ManagerInvitation.class))).thenAnswer(inv -> {
            ManagerInvitation s = inv.getArgument(0);
            s.setId(1L);
            return s;
        });

        ManagerInvitationResponse res = service.createInvitation(1L, 100L, req);

        assertEquals(1L, res.getId());
        assertEquals(100L, res.getTenantId());
        assertEquals("ABC Store", res.getCompanyName());
        assertEquals("abc", res.getSubdomain());
        assertEquals("MANAGER", res.getRole());
        assertEquals("PENDING", res.getStatus());
    }

    @Test
    @DisplayName("Gửi lời mời với role STAFF (đã đổi tên) hoặc role lạ bị từ chối 400 INVALID_ROLE")
    void createInvitation_OldStaffRoleRejected() {
        for (String role : new String[]{"STAFF", "ADMIN"}) {
            CreateManagerInvitationRequest req = new CreateManagerInvitationRequest("manager@smartomni.vn", role);
            BusinessException ex = assertThrows(BusinessException.class, () -> service.createInvitation(1L, 100L, req));
            assertEquals(HttpStatus.BAD_REQUEST, ex.getHttpStatus());
            assertEquals("INVALID_ROLE", ex.getErrorCode());
        }
        verify(managerInvitationRepository, never()).save(any(ManagerInvitation.class));
    }

    @Test
    @DisplayName("Gửi lời mời không chỉ định role -> mặc định MANAGER")
    void createInvitation_DefaultsToManager() {
        CreateManagerInvitationRequest req = new CreateManagerInvitationRequest("manager@smartomni.vn", null);
        when(userRepository.findByEmail("manager@smartomni.vn")).thenReturn(Optional.of(managerUser));
        when(managerInvitationRepository.existsByTenantIdAndInvitedEmailIgnoreCaseAndStatus(
                100L, "manager@smartomni.vn", InvitationStatus.PENDING)).thenReturn(false);
        when(tenantLookupRepository.findById(100L)).thenReturn(Optional.of(sampleTenant));
        when(managerInvitationRepository.save(any(ManagerInvitation.class))).thenAnswer(inv -> inv.getArgument(0));

        assertEquals("MANAGER", service.createInvitation(1L, 100L, req).getRole());
    }

    @Test
    @DisplayName("Gửi lời mời thất bại 404 USER_NOT_FOUND khi email chưa đăng ký")
    void createInvitation_UserNotFound() {
        CreateManagerInvitationRequest req = new CreateManagerInvitationRequest("missing@smartomni.vn", "MANAGER");
        when(userRepository.findByEmail("missing@smartomni.vn")).thenReturn(Optional.empty());

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.createInvitation(1L, 100L, req));
        assertEquals(HttpStatus.NOT_FOUND, ex.getHttpStatus());
        assertEquals("USER_NOT_FOUND", ex.getErrorCode());
    }

    @Test
    @DisplayName("Gửi lời mời thất bại 400 USER_ALREADY_IN_TENANT khi user đã thuộc cửa hàng khác")
    void createInvitation_UserAlreadyInTenant() {
        managerUser.setTenantId(200L);
        CreateManagerInvitationRequest req = new CreateManagerInvitationRequest("manager@smartomni.vn", "MANAGER");
        when(userRepository.findByEmail("manager@smartomni.vn")).thenReturn(Optional.of(managerUser));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.createInvitation(1L, 100L, req));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getHttpStatus());
        assertEquals("USER_ALREADY_IN_TENANT", ex.getErrorCode());
    }

    @Test
    @DisplayName("Gửi lời mời thất bại 409 INVITATION_ALREADY_PENDING khi đang có lời mời PENDING")
    void createInvitation_AlreadyPending() {
        CreateManagerInvitationRequest req = new CreateManagerInvitationRequest("manager@smartomni.vn", "MANAGER");
        when(userRepository.findByEmail("manager@smartomni.vn")).thenReturn(Optional.of(managerUser));
        when(managerInvitationRepository.existsByTenantIdAndInvitedEmailIgnoreCaseAndStatus(
                100L, "manager@smartomni.vn", InvitationStatus.PENDING)).thenReturn(true);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.createInvitation(1L, 100L, req));
        assertEquals(HttpStatus.CONFLICT, ex.getHttpStatus());
        assertEquals("INVITATION_ALREADY_PENDING", ex.getErrorCode());
    }

    @Test
    @DisplayName("Manager chấp nhận lời mời -> cập nhật tenantId, hủy lời mời khác và cấp AuthResponse mới")
    void acceptInvitation_Success_IssuesNewTokenWithTenant() {
        ManagerInvitation inv = ManagerInvitation.builder()
                .invitedEmail("manager@smartomni.vn")
                .invitedUserId(20L)
                .role("MANAGER")
                .status(InvitationStatus.PENDING)
                .invitedBy(1L)
                .expiresAt(Instant.now().plus(3, ChronoUnit.DAYS))
                .build();
        inv.setId(50L);
        inv.setTenantId(100L);

        ManagerInvitation other = ManagerInvitation.builder()
                .invitedEmail("manager@smartomni.vn")
                .invitedUserId(20L)
                .role("MANAGER")
                .status(InvitationStatus.PENDING)
                .invitedBy(2L)
                .expiresAt(Instant.now().plus(3, ChronoUnit.DAYS))
                .build();
        other.setId(51L);
        other.setTenantId(101L);

        when(userRepository.findById(20L)).thenReturn(Optional.of(managerUser));
        when(managerInvitationRepository.findByIdForInvitee(50L, 20L, "manager@smartomni.vn"))
                .thenReturn(Optional.of(inv));
        when(tenantLookupRepository.findById(100L)).thenReturn(Optional.of(sampleTenant));
        when(userRepository.save(any(User.class))).thenAnswer(i -> i.getArgument(0));
        when(managerInvitationRepository.save(any(ManagerInvitation.class))).thenAnswer(i -> i.getArgument(0));
        when(managerInvitationRepository.findOtherPendingForInvitee(
                50L, 20L, "manager@smartomni.vn", InvitationStatus.PENDING))
                .thenReturn(List.of(other));
        when(jwtTokenProvider.generateToken(20L, "MANAGER", 100L, "abc", 0L))
                .thenReturn("new.jwt.token.with.tenant");

        AuthResponse response = service.acceptInvitation(20L, 50L);

        assertEquals("new.jwt.token.with.tenant", response.getAccessToken());
        assertEquals(100L, response.getUserInfo().getTenantId());
        assertEquals("abc", response.getUserInfo().getSubdomain());
        assertEquals("MANAGER", response.getUserInfo().getRole());
        assertEquals(InvitationStatus.ACCEPTED, inv.getStatus());
        assertEquals(InvitationStatus.CANCELLED, other.getStatus());
    }

    @Test
    @DisplayName("Manager từ chối lời mời -> cập nhật status = DECLINED")
    void declineInvitation_Success() {
        ManagerInvitation inv = ManagerInvitation.builder()
                .invitedEmail("manager@smartomni.vn")
                .invitedUserId(20L)
                .role("MANAGER")
                .status(InvitationStatus.PENDING)
                .invitedBy(1L)
                .expiresAt(Instant.now().plus(3, ChronoUnit.DAYS))
                .build();
        inv.setId(50L);
        inv.setTenantId(100L);

        when(userRepository.findById(20L)).thenReturn(Optional.of(managerUser));
        when(managerInvitationRepository.findByIdForInvitee(50L, 20L, "manager@smartomni.vn"))
                .thenReturn(Optional.of(inv));
        when(managerInvitationRepository.save(any(ManagerInvitation.class))).thenAnswer(i -> i.getArgument(0));
        when(tenantLookupRepository.findById(100L)).thenReturn(Optional.of(sampleTenant));

        ManagerInvitationResponse res = service.declineInvitation(20L, 50L);

        assertEquals("DECLINED", res.getStatus());
        assertNotNull(res.getRespondedAt());
    }
}
