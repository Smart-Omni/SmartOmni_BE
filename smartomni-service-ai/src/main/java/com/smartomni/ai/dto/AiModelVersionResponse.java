package com.smartomni.ai.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * UC-31: Thông tin phiên bản mô hình AI theo Tenant (kèm RMSE và trạng thái).
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AiModelVersionResponse {

    private Long id;
    private Long tenantId;
    private String modelType;
    private String versionNumber;
    private String algorithm;
    private BigDecimal rmse;
    private BigDecimal mae;
    private BigDecimal wape;
    private BigDecimal baselineRmse;
    private BigDecimal baselineMae;
    private BigDecimal baselineWape;
    private Integer trainingRows;
    private Integer skuCount;
    private Integer historyDays;
    private String rollbackReason;
    private String status;
    private Instant trainedAt;
    private Instant createdAt;
}
