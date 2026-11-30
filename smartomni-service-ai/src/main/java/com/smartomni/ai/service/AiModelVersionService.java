package com.smartomni.ai.service;

import com.smartomni.ai.dto.AiModelVersionResponse;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

/**
 * UC-31: Service tra cứu lịch sử phiên bản mô hình AI theo Tenant.
 */
public interface AiModelVersionService {

    Page<AiModelVersionResponse> getModelHistory(
            Long tenantId,
            String modelType,
            String status,
            Pageable pageable);
}
