package com.smartomni.tenant.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * UC-29 (FR-057 / Luồng 7): Cảnh báo mức độ ảnh hưởng trước khi sửa hoặc vô hiệu hóa gói dịch vụ.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class PlanImpactWarningResponse {

    private Long planId;
    private String planName;
    private Long affectedTenantsCount;
    private Long activeAiTrainingJobsCount;
    private String warningMessage;
}
