package com.smartomni.ai.controller;

import com.smartomni.ai.dto.advisor.ConversationDetailResponse;
import com.smartomni.ai.dto.advisor.ConversationSummaryDto;
import com.smartomni.ai.dto.advisor.SendChatMessageRequest;
import com.smartomni.ai.dto.advisor.SendChatMessageResponse;
import com.smartomni.ai.service.AiChatService;
import com.smartomni.common.dto.ApiResponse;
import com.smartomni.common.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * PRO-plan AI Advisor persistent conversation endpoints backed by Google Gemini.
 */
@RestController
@RequestMapping("/api/v1/ai/advisor/conversations")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('TENANT_ADMIN', 'MANAGER')")
public class AiChatController {

    private final AiChatService aiChatService;

    @GetMapping
    public ApiResponse<List<ConversationSummaryDto>> listConversations() {
        return ApiResponse.success(aiChatService.listConversations(
                TenantContext.getTenantId(), TenantContext.getCurrentUserId()));
    }

    @PostMapping
    public ApiResponse<ConversationSummaryDto> createConversation() {
        return ApiResponse.success("Đã tạo cuộc trò chuyện mới",
                aiChatService.createConversation(TenantContext.getTenantId(), TenantContext.getCurrentUserId()));
    }

    @GetMapping("/{id}")
    public ApiResponse<ConversationDetailResponse> getConversation(@PathVariable Long id) {
        return ApiResponse.success(aiChatService.getConversation(
                TenantContext.getTenantId(), TenantContext.getCurrentUserId(), id));
    }

    @PostMapping("/{id}/messages")
    public ApiResponse<SendChatMessageResponse> sendMessage(
            @PathVariable Long id,
            @RequestBody SendChatMessageRequest request) {
        return ApiResponse.success(aiChatService.sendMessage(
                TenantContext.getTenantId(), TenantContext.getCurrentUserId(), id, request));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> deleteConversation(@PathVariable Long id) {
        aiChatService.deleteConversation(TenantContext.getTenantId(), TenantContext.getCurrentUserId(), id);
        return ApiResponse.success("Đã xóa cuộc trò chuyện", null);
    }
}
