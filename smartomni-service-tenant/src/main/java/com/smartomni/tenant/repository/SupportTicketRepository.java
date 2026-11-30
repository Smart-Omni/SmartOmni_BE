package com.smartomni.tenant.repository;

import com.smartomni.tenant.entity.SupportTicket;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.util.List;

@org.springframework.transaction.annotation.Transactional(readOnly = true)
public interface SupportTicketRepository extends JpaRepository<SupportTicket, Long>, JpaSpecificationExecutor<SupportTicket> {
    List<SupportTicket> findByTenantId(Long tenantId);
}
