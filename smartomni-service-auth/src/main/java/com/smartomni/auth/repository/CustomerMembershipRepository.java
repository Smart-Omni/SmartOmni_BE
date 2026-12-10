package com.smartomni.auth.repository;

import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * Native access to customer_shop_memberships (V37): which shops a global CUSTOMER account has joined.
 * Callers run inside a transaction with the RLS context that allows the statement
 * (super_admin during login/register/switch-shop, or app.auth_user_id for the customer's own rows).
 */
@Repository
@RequiredArgsConstructor
public class CustomerMembershipRepository {

    private final EntityManager entityManager;

    /** Records that the customer joined the shop; no-op when already a member. */
    public void join(Long tenantId, Long customerId) {
        entityManager.createNativeQuery(
                        "INSERT INTO customer_shop_memberships (tenant_id, customer_id) VALUES (:tenantId, :customerId) "
                                + "ON CONFLICT (tenant_id, customer_id) DO NOTHING")
                .setParameter("tenantId", tenantId)
                .setParameter("customerId", customerId)
                .executeUpdate();
    }

    public boolean isMember(Long tenantId, Long customerId) {
        List<?> rows = entityManager.createNativeQuery(
                        "SELECT 1 FROM customer_shop_memberships WHERE tenant_id = :tenantId AND customer_id = :customerId")
                .setParameter("tenantId", tenantId)
                .setParameter("customerId", customerId)
                .getResultList();
        return rows != null && !rows.isEmpty();
    }

    public List<Long> findTenantIds(Long customerId) {
        List<?> rows = entityManager.createNativeQuery(
                        "SELECT tenant_id FROM customer_shop_memberships WHERE customer_id = :customerId ORDER BY joined_at")
                .setParameter("customerId", customerId)
                .getResultList();
        return rows.stream().map(row -> ((Number) row).longValue()).toList();
    }
}
