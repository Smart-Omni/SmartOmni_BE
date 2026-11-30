package com.smartomni.tenant.service;

import com.smartomni.tenant.dto.CreateSupportTicketRequest;
import com.smartomni.tenant.dto.SupportTicketResponse;
import com.smartomni.tenant.dto.UpdateTicketStatusRequest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

/**
 * UC-28 / Luồng 13: Service quản lý Support Tickets cho Tenant và Super Admin.
 */
public interface SupportTicketService {

    SupportTicketResponse createTicket(CreateSupportTicketRequest request);

    Page<SupportTicketResponse> listTickets(
            String status,
            Long tenantId,
            Long assignedTo,
            Boolean isSecurityRelated,
            Pageable pageable);

    SupportTicketResponse assignTicket(Long ticketId, Long assigneeId);

    SupportTicketResponse updateTicketStatus(Long ticketId, UpdateTicketStatusRequest request);
}
