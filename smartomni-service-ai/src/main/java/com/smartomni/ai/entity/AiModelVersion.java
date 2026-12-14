package com.smartomni.ai.entity;

import com.fasterxml.jackson.databind.JsonNode;
import com.smartomni.common.entity.BaseTenantEntity;
import com.smartomni.common.persistence.LowercasePostgreSQLEnumJdbcType;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.JdbcType;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * UC-37: Huan luyen & Rollback mo hinh AI theo Tenant.
 * UC-31: Xem lich su phien ban mo hinh AI theo Tenant.
 * Registry tenant_id -> model version dang active, kem RMSE/MAE/WAPE va baseline de so sanh khi retrain.
 */
@Getter
@Setter
@Entity
@Table(name = "ai_model_versions")
public class AiModelVersion extends BaseTenantEntity {

    @Enumerated(EnumType.STRING)
    @JdbcType(LowercasePostgreSQLEnumJdbcType.class)
    @Column(name = "model_type", nullable = false, columnDefinition = "model_type")
    private ModelType modelType;

    @Column(name = "version_number")
    private String versionNumber;

    @Column(name = "algorithm", length = 64)
    private String algorithm;

    @Column(precision = 10, scale = 4)
    private BigDecimal rmse;

    @Column(precision = 10, scale = 4)
    private BigDecimal mae;

    @Column(precision = 10, scale = 4)
    private BigDecimal wape;

    @Column(name = "baseline_rmse", precision = 10, scale = 4)
    private BigDecimal baselineRmse;

    @Column(name = "baseline_mae", precision = 10, scale = 4)
    private BigDecimal baselineMae;

    @Column(name = "baseline_wape", precision = 10, scale = 4)
    private BigDecimal baselineWape;

    @Column(name = "training_rows")
    private Integer trainingRows;

    @Column(name = "sku_count")
    private Integer skuCount;

    @Column(name = "history_days")
    private Integer historyDays;

    @Column(name = "rollback_reason", length = 128)
    private String rollbackReason;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "feature_importance_json", columnDefinition = "jsonb")
    private JsonNode featureImportanceJson;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "backtest_summary_json", columnDefinition = "jsonb")
    private JsonNode backtestSummaryJson;

    @Enumerated(EnumType.STRING)
    @JdbcType(LowercasePostgreSQLEnumJdbcType.class)
    @Column(nullable = false, columnDefinition = "model_status")
    private ModelStatus status = ModelStatus.TRAINING;

    @Column(name = "trained_at")
    private Instant trainedAt;

    public enum ModelType { DEMAND_FORECASTING, RECOMMENDATION }
    public enum ModelStatus { TRAINING, ACTIVE, ROLLED_BACK }
}
