package com.smartomni.ai.controller;

import com.smartomni.ai.dto.AiModelVersionResponse;
import com.smartomni.ai.service.AiModelVersionService;
import com.smartomni.common.dto.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * UC-31: Controller xem lịch sử phiên bản mô hình AI theo Tenant (kèm RMSE, trạng thái).
 */
@RestController
@RequestMapping("/api/v1/ai/models")
@RequiredArgsConstructor
public class AiModelVersionController {

    private final AiModelVersionService aiModelVersionService;

    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'TENANT_ADMIN')")
    @GetMapping
    public ApiResponse<Page<AiModelVersionResponse>> getModelHistory(
            @RequestParam(required = false) Long tenantId,
            @RequestParam(required = false) String modelType,
            @RequestParam(required = false) String status,
            Pageable pageable) {
        return ApiResponse.success(
                aiModelVersionService.getModelHistory(tenantId, modelType, status, pageable));
    }
}
