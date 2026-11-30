package com.smartomni.tenant.entity;

import com.smartomni.common.entity.BaseEntity;
import com.smartomni.common.persistence.LowercasePostgreSQLEnumJdbcType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.JdbcType;

import java.time.Instant;

/**
 * UC-27 / Luồng 14: Nhật ký cảnh báo bảo mật & vi phạm cô lập dữ liệu (RLS) giữa các Tenant.
 * Kế thừa BaseEntity vì tenant_id là nullable (sự kiện mức hệ thống không gắn tenant).
 */
@Getter
@Setter
@Entity
@Table(name = "security_audit_logs")
public class SecurityAuditLog extends BaseEntity {

    @Column(name = "tenant_id")
    private Long tenantId;

    @Enumerated(EnumType.STRING)
    @JdbcType(LowercasePostgreSQLEnumJdbcType.class)
    @Column(name = "event_type", nullable = false, columnDefinition = "security_event_type")
    private SecurityEventType eventType;

    @Column(name = "severity", nullable = false, length = 20)
    private String severity = "MEDIUM";

    @Column(columnDefinition = "TEXT")
    private String details;

    @Column(name = "session_tenant_id")
    private Long sessionTenantId;

    @Column(name = "review_status", nullable = false, length = 20)
    private String reviewStatus = "OPEN";

    @Column(name = "reviewed_by")
    private Long reviewedBy;

    @Column(name = "reviewed_at")
    private Instant reviewedAt;

    @Column(name = "review_note", columnDefinition = "TEXT")
    private String reviewNote;

    @Column(name = "detected_at")
    private Instant detectedAt;

    public enum SecurityEventType {
        RLS_VIOLATION,
        CROSS_TENANT_TEST,
        LOGIN_FAILURE,
        BRUTE_FORCE_LOCK
    }
}
