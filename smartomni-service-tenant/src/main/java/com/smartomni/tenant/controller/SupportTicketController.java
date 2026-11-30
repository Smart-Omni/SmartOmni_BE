package com.smartomni.tenant.controller;

import com.smartomni.common.dto.ApiResponse;
import com.smartomni.tenant.dto.CreateSupportTicketRequest;
import com.smartomni.tenant.dto.SupportTicketResponse;
import com.smartomni.tenant.dto.UpdateTicketStatusRequest;
import com.smartomni.tenant.service.SupportTicketService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * UC-28 / Luồng 13: Controller quản lý Support Tickets cho Tenant & Super Admin.
 */
@RestController
@RequestMapping("/api/v1/support-tickets")
@RequiredArgsConstructor
public class SupportTicketController {

    private final SupportTicketService supportTicketService;

    @PreAuthorize("hasAnyRole('TENANT_ADMIN', 'MANAGER')")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<SupportTicketResponse> createTicket(@Valid @RequestBody CreateSupportTicketRequest request) {
        return ApiResponse.success("Tạo yêu cầu hỗ trợ thành công", supportTicketService.createTicket(request));
    }

    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'TENANT_ADMIN', 'MANAGER')")
    @GetMapping
    public ApiResponse<Page<SupportTicketResponse>> listTickets(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long tenantId,
            @RequestParam(required = false) Long assignedTo,
            @RequestParam(required = false) Boolean isSecurityRelated,
            Pageable pageable) {
        return ApiResponse.success(
                supportTicketService.listTickets(status, tenantId, assignedTo, isSecurityRelated, pageable));
    }

    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @PatchMapping("/{id}/assign")
    public ApiResponse<SupportTicketResponse> assignTicket(
            @PathVariable Long id,
            @RequestParam(required = false) Long assigneeId,
            @RequestBody(required = false) Map<String, Object> body) {
        Long effectiveAssigneeId = assigneeId;
        if (effectiveAssigneeId == null && body != null && body.get("assigneeId") instanceof Number num) {
            effectiveAssigneeId = num.longValue();
        }
        return ApiResponse.success("Đã tiếp nhận và phân công xử lý ticket",
                supportTicketService.assignTicket(id, effectiveAssigneeId));
    }

    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @PatchMapping("/{id}/status")
    public ApiResponse<SupportTicketResponse> updateTicketStatus(
            @PathVariable Long id,
            @Valid @RequestBody UpdateTicketStatusRequest request) {
        return ApiResponse.success("Đã cập nhật trạng thái yêu cầu hỗ trợ",
                supportTicketService.updateTicketStatus(id, request));
    }
}
