package com.smartomni.ai.controller;

import com.smartomni.ai.dto.calendar.CalendarDecisionRequest;
import com.smartomni.ai.dto.calendar.CalendarMonthResponse;
import com.smartomni.ai.dto.calendar.CalendarMonthResponse.CalendarEventItem;
import com.smartomni.ai.dto.calendar.EventImpactResponse;
import com.smartomni.ai.dto.calendar.UpsertShopEventRequest;
import com.smartomni.ai.service.SalesCalendarService;
import com.smartomni.common.dto.ApiResponse;
import com.smartomni.common.tenant.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.ZoneId;

/**
 * Multi-tenant Sales Calendar ("Lịch sale & sự kiện") endpoints.
 * Open to both FREE and PRO plans so merchants can record campaign plans and build historical uplift context.
 */
@RestController
@RequestMapping("/api/v1/ai/calendar")
@RequiredArgsConstructor
@PreAuthorize("hasAnyRole('TENANT_ADMIN', 'MANAGER')")
public class SalesCalendarController {

    private static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    private final SalesCalendarService salesCalendarService;

    @GetMapping("/month")
    public ApiResponse<CalendarMonthResponse> getMonth(
            @RequestParam(required = false) Integer year,
            @RequestParam(required = false) Integer month) {
        LocalDate today = LocalDate.now(VN_ZONE);
        int effectiveYear = year != null ? year : today.getYear();
        int effectiveMonth = month != null ? month : today.getMonthValue();
        return ApiResponse.success(salesCalendarService.getMonth(TenantContext.getTenantId(), effectiveYear, effectiveMonth));
    }

    @PostMapping("/events")
    public ApiResponse<CalendarEventItem> createShopEvent(@RequestBody UpsertShopEventRequest request) {
        return ApiResponse.success("Đã thêm sự kiện vào lịch",
                salesCalendarService.createShopEvent(TenantContext.getTenantId(), TenantContext.getCurrentUserId(), request));
    }

    @PutMapping("/events/{id}")
    public ApiResponse<CalendarEventItem> updateShopEvent(
            @PathVariable Long id,
            @RequestBody UpsertShopEventRequest request) {
        return ApiResponse.success("Đã cập nhật sự kiện",
                salesCalendarService.updateShopEvent(TenantContext.getTenantId(), TenantContext.getCurrentUserId(), id, request));
    }

    @DeleteMapping("/events/{id}")
    public ApiResponse<Void> deleteShopEvent(@PathVariable Long id) {
        salesCalendarService.deleteShopEvent(TenantContext.getTenantId(), id);
        return ApiResponse.success("Đã xóa sự kiện", null);
    }

    @PutMapping("/decisions/{templateKey}")
    public ApiResponse<CalendarEventItem> upsertDecision(
            @PathVariable String templateKey,
            @RequestBody CalendarDecisionRequest request) {
        return ApiResponse.success("Đã lưu kế hoạch tham gia",
                salesCalendarService.upsertDecision(TenantContext.getTenantId(), TenantContext.getCurrentUserId(), templateKey, request));
    }

    @DeleteMapping("/decisions/{templateKey}")
    public ApiResponse<Void> clearDecision(@PathVariable String templateKey) {
        salesCalendarService.clearDecision(TenantContext.getTenantId(), templateKey);
        return ApiResponse.success("Đã bỏ lựa chọn tham gia", null);
    }

    @GetMapping("/events/{eventKey}/impact")
    public ApiResponse<EventImpactResponse> getEventImpact(@PathVariable String eventKey) {
        return ApiResponse.success(salesCalendarService.computeEventImpact(TenantContext.getTenantId(), eventKey));
    }
}
