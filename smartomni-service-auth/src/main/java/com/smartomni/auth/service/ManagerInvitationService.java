package com.smartomni.auth.service;

import com.smartomni.auth.dto.AuthResponse;
import com.smartomni.auth.dto.CreateManagerInvitationRequest;
import com.smartomni.auth.dto.ManagerInvitationResponse;

import java.util.List;

/**
 * Service quản lý lời mời nhân viên gia nhập cửa hàng (Manager Onboarding via Invitation).
 */
public interface ManagerInvitationService {

    ManagerInvitationResponse createInvitation(Long inviterUserId, Long tenantId, CreateManagerInvitationRequest request);

    List<ManagerInvitationResponse> listTenantInvitations(Long tenantId);

    void cancelInvitation(Long tenantId, Long invitationId);

    List<ManagerInvitationResponse> listMyInvitations(Long userId);

    AuthResponse acceptInvitation(Long userId, Long invitationId);

    ManagerInvitationResponse declineInvitation(Long userId, Long invitationId);
}
