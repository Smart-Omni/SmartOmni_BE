package com.smartomni.order.entity;

import org.hibernate.annotations.JdbcType;
import com.smartomni.common.persistence.LowercasePostgreSQLEnumJdbcType;
import com.smartomni.common.entity.BaseTenantEntity;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * UC-10: Theo doi & xu ly don hang.
 * Unique constraint (tenant_id, platform, platform_order_id) chinh la co che
 * chong trung lap (idempotency) khi Webhook va Polling cung ghi nhan 1 don (FR-025).
 */
@Getter
@Setter
@Entity
@Table(name = "orders", uniqueConstraints = @UniqueConstraint(columnNames = {"tenant_id", "connection_id", "platform_order_id"}))
public class Order extends BaseTenantEntity {

    @Enumerated(EnumType.STRING)
    @JdbcType(LowercasePostgreSQLEnumJdbcType.class)
    @Column(nullable = false, columnDefinition = "platform_type")
    private Platform platform;

    @Column(name = "connection_id")
    private Long connectionId;

    @Column(name = "platform_order_id")
    private String platformOrderId;

    @Enumerated(EnumType.STRING)
    @JdbcType(LowercasePostgreSQLEnumJdbcType.class)
    @Column(nullable = false, columnDefinition = "order_status")
    private OrderStatus status = OrderStatus.PENDING;

    @Column(name = "sla_deadline")
    private Instant slaDeadline;

    /** Marketplace milestones (TikTok rts/collection/delivery/cancel time); display only, never drive the status. */
    @Column(name = "platform_rts_at")
    private Instant platformRtsAt;

    @Column(name = "platform_collected_at")
    private Instant platformCollectedAt;

    @Column(name = "platform_delivered_at")
    private Instant platformDeliveredAt;

    @Column(name = "platform_cancelled_at")
    private Instant platformCancelledAt;

    @Column(name = "platform_collection_due_at")
    private Instant platformCollectionDueAt;

    @Column(name = "cancel_by", length = 32)
    private String cancelBy;

    @Column(name = "cancel_reason", length = 255)
    private String cancelReason;

    @Column(name = "shipping_method")
    private String shippingMethod;

    @Column(name = "tracking_number")
    private String trackingNumber;

    @Column(name = "courier_scanned_at")
    private Instant courierScannedAt;

    @Column(name = "customer_name")
    private String customerName;

    @Column(name = "customer_phone")
    private String customerPhone;

    @Column(name = "shipping_address", columnDefinition = "TEXT")
    private String shippingAddress;

    @Column(name = "total_amount")
    private BigDecimal totalAmount;

    @Column(name = "marketplace_created_at")
    private Instant marketplaceCreatedAt;

    @Column(name = "marketplace_cancelled_at")
    private Instant marketplaceCancelledAt;

    @Column(name = "original_product_price")
    private BigDecimal originalProductPrice;

    @Column(name = "seller_discount")
    private BigDecimal sellerDiscount;

    @Column(name = "platform_discount")
    private BigDecimal platformDiscount;

    @Column(name = "merchandise_value")
    private BigDecimal merchandiseValue;

    @Column(name = "buyer_paid_shipping_fee")
    private BigDecimal buyerPaidShippingFee;

    @Column(name = "shipping_fee_seller_discount")
    private BigDecimal shippingFeeSellerDiscount;

    @Column(name = "tax_amount")
    private BigDecimal taxAmount;

    @Enumerated(EnumType.STRING)
    @JdbcType(LowercasePostgreSQLEnumJdbcType.class)
    @Column(nullable = false, columnDefinition = "order_source")
    private OrderSource source; // WEBHOOK | POLLING | MANUAL - FR-025

    @Column(name = "return_reason", length = 255)
    private String returnReason;

    @Column(name = "reject_reason", length = 500)
    private String rejectReason;

    @Column(name = "evidence_urls", columnDefinition = "TEXT")
    private String evidenceUrls;

    @Column(name = "restock_status", length = 50)
    private String restockStatus;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "eligible_for_points_at")
    private Instant eligibleForPointsAt;

    /** Platform update_time of the last applied marketplace state; older events are ignored. */
    @Column(name = "platform_updated_at")
    private Instant platformUpdatedAt;

    /** Why the order needs manual reconciliation (e.g. SKU_UNMAPPED). */
    @Column(name = "reconciliation_reason", length = 64)
    private String reconciliationReason;

    public enum Platform { SHOPEE, TIKTOK_SHOP }
    public enum OrderStatus { PENDING, TO_SHIP, SHIPPED, DELIVERING, COMPLETED, CANCELLED, RETURNED, ON_HOLD }
    public enum OrderSource { WEBHOOK, POLLING, MANUAL }
}
