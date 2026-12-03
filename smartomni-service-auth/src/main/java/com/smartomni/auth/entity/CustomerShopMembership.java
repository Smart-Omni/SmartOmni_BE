package com.smartomni.auth.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.Instant;

/**
 * Read model of customer_shop_memberships (V37), used in JPQL filters such as the shop's customer list.
 * Writes go through {@code CustomerMembershipRepository} (native INSERT ... ON CONFLICT DO NOTHING).
 */
@Entity
@Table(name = "customer_shop_memberships")
@IdClass(CustomerShopMembership.Key.class)
@Getter
@NoArgsConstructor
@AllArgsConstructor
public class CustomerShopMembership {

    @Id
    @Column(name = "tenant_id", nullable = false, updatable = false)
    private Long tenantId;

    @Id
    @Column(name = "customer_id", nullable = false, updatable = false)
    private Long customerId;

    @Column(name = "joined_at", nullable = false, insertable = false, updatable = false)
    private Instant joinedAt;

    @Getter
    @NoArgsConstructor
    @AllArgsConstructor
    @lombok.EqualsAndHashCode
    public static class Key implements Serializable {
        private Long tenantId;
        private Long customerId;
    }
}
