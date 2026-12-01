package com.smartomni.tenant.repository;

import com.smartomni.tenant.entity.Tenant;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

@org.springframework.transaction.annotation.Transactional(readOnly = true)
public interface TenantRepository extends JpaRepository<Tenant, Long>, JpaSpecificationExecutor<Tenant> {
    boolean existsBySubdomain(String subdomain);
    Optional<Tenant> findBySubdomain(String subdomain);

    // UC-25: Quan ly danh sach Tenant - tim kiem/loc theo ten, trang thai
    Page<Tenant> findByNameContainingIgnoreCaseOrSubdomainContainingIgnoreCase(String name, String subdomain, Pageable pageable);

    // UC-29: Dem so luong Tenant dang su dung mot goi dich vu
    long countByPlanId(Long planId);

    @Query("SELECT t.planId, COUNT(t) FROM Tenant t WHERE t.planId IS NOT NULL GROUP BY t.planId")
    List<Object[]> countTenantsGroupedByPlanId();

    // UC-25: Dem tong so don hang theo danh sach tenant_id (tranh N+1)
    @Query(value = "SELECT o.tenant_id, COUNT(*) FROM orders o WHERE o.tenant_id IN (:tenantIds) GROUP BY o.tenant_id", nativeQuery = true)
    List<Object[]> countOrdersByTenantIds(@Param("tenantIds") List<Long> tenantIds);
}
