package com.smartomni.tenant.service.impl;

import com.smartomni.common.exception.BusinessException;
import com.smartomni.common.exception.ResourceNotFoundException;
import com.smartomni.common.tenant.TenantContext;
import com.smartomni.tenant.dto.CreateSupportTicketRequest;
import com.smartomni.tenant.dto.SupportTicketResponse;
import com.smartomni.tenant.dto.UpdateTicketStatusRequest;
import com.smartomni.tenant.entity.SupportTicket;
import com.smartomni.tenant.entity.Tenant;
import com.smartomni.tenant.repository.SecurityAuditLogRepository;
import com.smartomni.tenant.repository.SupportTicketRepository;
import com.smartomni.tenant.repository.TenantRepository;
import com.smartomni.tenant.service.SupportTicketService;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Implementation of UC-28 / Luồng 13: Support Tickets cho Tenant & Super Admin.
 */
@Service
@RequiredArgsConstructor
public class SupportTicketServiceImpl implements SupportTicketService {

    private static final Set<String> VALID_PRIORITIES = Set.of("LOW", "MEDIUM", "HIGH", "CRITICAL");

    private final SupportTicketRepository supportTicketRepository;
    private final TenantRepository tenantRepository;
    private final SecurityAuditLogRepository securityAuditLogRepository;

    @Override
    @Transactional
    public SupportTicketResponse createTicket(CreateSupportTicketRequest request) {
        Long tenantId = TenantContext.getTenantId();
        if (tenantId == null) {
            throw new BusinessException("Không tìm thấy thông tin tenant trong context",
                    HttpStatus.BAD_REQUEST, "TENANT_REQUIRED");
        }

        String priority = normalizePriority(request.getPriority());
        Instant now = Instant.now();
        long slaHours = ("HIGH".equals(priority) || "CRITICAL".equals(priority)) ? 24L : 48L;

        if (request.getSecurityAuditLogId() != null
                && !securityAuditLogRepository.existsById(request.getSecurityAuditLogId())) {
            throw new ResourceNotFoundException("Không tìm thấy bản ghi cảnh báo bảo mật với ID: " + request.getSecurityAuditLogId());
        }

        SupportTicket ticket = new SupportTicket();
        ticket.setTenantId(tenantId);
        ticket.setCreatedBy(TenantContext.getCurrentUserId());
        ticket.setSubject(request.getSubject().trim());
        ticket.setDescription(request.getDescription().trim());
        ticket.setStatus(SupportTicket.TicketStatus.OPEN);
        ticket.setPriority(priority);
        ticket.setIsSecurityRelated(Boolean.TRUE.equals(request.getIsSecurityRelated()));
        ticket.setSecurityAuditLogId(request.getSecurityAuditLogId());
        ticket.setSlaDueAt(now.plus(slaHours, ChronoUnit.HOURS));

        SupportTicket saved = supportTicketRepository.save(ticket);
        String tenantName = tenantRepository.findById(tenantId).map(Tenant::getName).orElse(null);
        return toResponse(saved, tenantName);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<SupportTicketResponse> listTickets(
            String status,
            Long tenantId,
            Long assignedTo,
            Boolean isSecurityRelated,
            Pageable pageable) {
        SupportTicket.TicketStatus statusFilter = parseTicketStatus(status);
        Long effectiveTenantId = TenantContext.isSuperAdmin() ? tenantId : TenantContext.getTenantId();

        if (!TenantContext.isSuperAdmin() && effectiveTenantId == null) {
            throw new BusinessException("Không tìm thấy thông tin tenant trong context",
                    HttpStatus.BAD_REQUEST, "TENANT_REQUIRED");
        }

        Specification<SupportTicket> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            if (effectiveTenantId != null) {
                predicates.add(cb.equal(root.get("tenantId"), effectiveTenantId));
            }
            if (statusFilter != null) {
                predicates.add(cb.equal(root.get("status"), statusFilter));
            }
            if (assignedTo != null) {
                predicates.add(cb.equal(root.get("assignedTo"), assignedTo));
            }
            if (isSecurityRelated != null) {
                predicates.add(cb.equal(root.get("isSecurityRelated"), isSecurityRelated));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };

        Pageable effectivePageable = pageable.getSort().isSorted()
                ? pageable
                : PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by(Sort.Direction.DESC, "createdAt"));

        Page<SupportTicket> page = supportTicketRepository.findAll(spec, effectivePageable);
        List<SupportTicket> tickets = page.getContent();
        if (tickets.isEmpty()) {
            return new PageImpl<>(Collections.emptyList(), effectivePageable, page.getTotalElements());
        }

        Set<Long> tenantIds = tickets.stream()
                .map(SupportTicket::getTenantId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());

        Map<Long, String> tenantNameMap = tenantIds.isEmpty()
                ? Collections.emptyMap()
                : tenantRepository.findAllById(tenantIds).stream()
                .collect(Collectors.toMap(Tenant::getId, Tenant::getName, (a, b) -> a));

        List<SupportTicketResponse> content = tickets.stream()
                .map(t -> toResponse(t, tenantNameMap.get(t.getTenantId())))
                .toList();

        return new PageImpl<>(content, effectivePageable, page.getTotalElements());
    }

    @Override
    @Transactional
    public SupportTicketResponse assignTicket(Long ticketId, Long assigneeId) {
        SupportTicket ticket = getTicketOrThrow(ticketId);
        Long targetAssignee = assigneeId != null ? assigneeId : TenantContext.getCurrentUserId();
        ticket.setAssignedTo(targetAssignee);
        if (ticket.getStatus() == SupportTicket.TicketStatus.OPEN) {
            ticket.setStatus(SupportTicket.TicketStatus.IN_PROGRESS);
        }

        SupportTicket saved = supportTicketRepository.save(ticket);
        String tenantName = saved.getTenantId() != null
                ? tenantRepository.findById(saved.getTenantId()).map(Tenant::getName).orElse(null)
                : null;
        return toResponse(saved, tenantName);
    }

    @Override
    @Transactional
    public SupportTicketResponse updateTicketStatus(Long ticketId, UpdateTicketStatusRequest request) {
        SupportTicket ticket = getTicketOrThrow(ticketId);

        if (request.getSecurityAuditLogId() != null
                && !securityAuditLogRepository.existsById(request.getSecurityAuditLogId())) {
            throw new ResourceNotFoundException("Không tìm thấy bản ghi cảnh báo bảo mật với ID: " + request.getSecurityAuditLogId());
        }

        SupportTicket.TicketStatus targetStatus = request.getStatus() == UpdateTicketStatusRequest.TargetTicketStatus.RESOLVED
                ? SupportTicket.TicketStatus.RESOLVED
                : SupportTicket.TicketStatus.IN_PROGRESS;

        ticket.setStatus(targetStatus);
        if (ticket.getAssignedTo() == null) {
            ticket.setAssignedTo(TenantContext.getCurrentUserId());
        }
        if (request.getResolutionNote() != null) {
            ticket.setResolutionNote(request.getResolutionNote());
        }
        if (request.getIsSecurityRelated() != null) {
            ticket.setIsSecurityRelated(request.getIsSecurityRelated());
        }
        if (request.getSecurityAuditLogId() != null) {
            ticket.setSecurityAuditLogId(request.getSecurityAuditLogId());
        }
        if (targetStatus == SupportTicket.TicketStatus.RESOLVED) {
            ticket.setResolvedAt(Instant.now());
        } else {
            ticket.setResolvedAt(null);
        }

        SupportTicket saved = supportTicketRepository.save(ticket);
        String tenantName = saved.getTenantId() != null
                ? tenantRepository.findById(saved.getTenantId()).map(Tenant::getName).orElse(null)
                : null;
        return toResponse(saved, tenantName);
    }

    private SupportTicket getTicketOrThrow(Long ticketId) {
        return supportTicketRepository.findById(ticketId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy yêu cầu hỗ trợ với ID: " + ticketId));
    }

    private String normalizePriority(String rawPriority) {
        if (rawPriority == null || rawPriority.isBlank()) {
            return "MEDIUM";
        }
        String normalized = rawPriority.trim().toUpperCase(Locale.ROOT);
        if (!VALID_PRIORITIES.contains(normalized)) {
            throw new BusinessException("Độ ưu tiên không hợp lệ (chỉ chấp nhận LOW, MEDIUM, HIGH, CRITICAL)",
                    HttpStatus.BAD_REQUEST, "INVALID_TICKET_PRIORITY");
        }
        return normalized;
    }

    private SupportTicket.TicketStatus parseTicketStatus(String rawStatus) {
        if (rawStatus == null || rawStatus.isBlank()) {
            return null;
        }
        try {
            return SupportTicket.TicketStatus.valueOf(rawStatus.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BusinessException("Trạng thái ticket không hợp lệ (chỉ chấp nhận OPEN, IN_PROGRESS, RESOLVED)",
                    HttpStatus.BAD_REQUEST, "INVALID_TICKET_STATUS");
        }
    }

    private SupportTicketResponse toResponse(SupportTicket ticket, String tenantName) {
        boolean isResolved = ticket.getStatus() == SupportTicket.TicketStatus.RESOLVED;
        boolean overdue = !isResolved
                && ticket.getSlaDueAt() != null
                && Instant.now().isAfter(ticket.getSlaDueAt());

        return SupportTicketResponse.builder()
                .id(ticket.getId())
                .tenantId(ticket.getTenantId())
                .tenantName(tenantName)
                .createdBy(ticket.getCreatedBy())
                .assignedTo(ticket.getAssignedTo())
                .subject(ticket.getSubject())
                .description(ticket.getDescription())
                .status(ticket.getStatus() != null ? ticket.getStatus().name() : SupportTicket.TicketStatus.OPEN.name())
                .priority(ticket.getPriority() != null ? ticket.getPriority() : "MEDIUM")
                .isSecurityRelated(Boolean.TRUE.equals(ticket.getIsSecurityRelated()))
                .securityAuditLogId(ticket.getSecurityAuditLogId())
                .resolutionNote(ticket.getResolutionNote())
                .slaDueAt(ticket.getSlaDueAt())
                .overdue(overdue)
                .createdAt(ticket.getCreatedAt())
                .updatedAt(ticket.getUpdatedAt())
                .resolvedAt(ticket.getResolvedAt())
                .build();
    }
}
