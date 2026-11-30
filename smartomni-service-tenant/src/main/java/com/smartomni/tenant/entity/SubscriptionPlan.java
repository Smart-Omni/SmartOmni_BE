package com.smartomni.tenant.entity;

import com.smartomni.common.entity.BaseEntity;
import com.smartomni.common.persistence.LowercasePostgreSQLEnumJdbcType;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.JdbcType;

import java.math.BigDecimal;

/** UC-29: Cau hinh/dinh nghia goi dich vu he thong (Super Admin). */
@Getter
@Setter
@Entity
@Table(name = "subscription_plans")
public class SubscriptionPlan extends BaseEntity {

    @Column(nullable = false, unique = true)
    private String name; // FREE, PRO...

    @Column(columnDefinition = "TEXT")
    private String description;

    private BigDecimal price;

    @Enumerated(EnumType.STRING)
    @JdbcType(LowercasePostgreSQLEnumJdbcType.class)
    @Column(name = "billing_interval", columnDefinition = "billing_interval")
    private BillingInterval billingInterval = BillingInterval.MONTHLY;

    @Column(name = "max_skus")
    private Integer maxSkus;

    @Column(name = "max_marketplace_connections")
    private Integer maxMarketplaceConnections;

    @Column(name = "storage_limit_mb")
    private Integer storageLimitMb;

    @Column(name = "updated_by")
    private Long updatedBy;

    @Column(name = "is_active", nullable = false)
    private Boolean isActive = true;

    public enum BillingInterval {
        MONTHLY,
        YEARLY
    }
}
