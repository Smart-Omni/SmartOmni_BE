package com.smartomni.ai.dto.advisor;

import java.util.List;

public record PlanningConfigsResponse(
        PlanningConfigDto tenantDefault,
        List<PlanningConfigDto> skuOverrides
) {}
