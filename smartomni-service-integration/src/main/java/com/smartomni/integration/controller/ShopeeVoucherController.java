package com.smartomni.integration.controller;

import com.smartomni.common.dto.ApiResponse;
import com.smartomni.integration.dto.shopee.CreateShopeeVoucherRequest;
import com.smartomni.integration.dto.shopee.ShopeeVoucherDto;
import com.smartomni.integration.service.shopee.ShopeeVoucherService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * Tenant Admin / Manager endpoints for live Shopee voucher management (list, detail, create, end).
 */
@RestController
@RequestMapping("/api/v1/marketplace-connections/shopee/vouchers")
@RequiredArgsConstructor
public class ShopeeVoucherController {

    private final ShopeeVoucherService voucherService;

    @GetMapping
    public ApiResponse<List<ShopeeVoucherDto>> list(@RequestParam(defaultValue = "all") String status) {
        return ApiResponse.success(voucherService.listVouchers(status));
    }

    @GetMapping("/{voucherId}")
    public ApiResponse<ShopeeVoucherDto> detail(@PathVariable long voucherId) {
        return ApiResponse.success(voucherService.getVoucher(voucherId));
    }

    @PostMapping
    public ResponseEntity<ApiResponse<ShopeeVoucherDto>> create(@RequestBody CreateShopeeVoucherRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success("Shopee voucher created", voucherService.createVoucher(request)));
    }

    @PostMapping("/{voucherId}/end")
    public ApiResponse<ShopeeVoucherDto> end(@PathVariable long voucherId) {
        return ApiResponse.success("Shopee voucher ended", voucherService.endVoucher(voucherId));
    }
}
