package com.smartomni.tenant.repository;

import com.smartomni.tenant.entity.SecurityAuditLog;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Transactional(readOnly = true)
public interface SecurityAuditLogRepository extends JpaRepository<SecurityAuditLog, Long>, JpaSpecificationExecutor<SecurityAuditLog> {

    long countByTenantId(Long tenantId);

    @Query("SELECT l.tenantId, COUNT(l) FROM SecurityAuditLog l WHERE l.tenantId IN (:tenantIds) GROUP BY l.tenantId")
    List<Object[]> countByTenantIds(@Param("tenantIds") List<Long> tenantIds);
}
