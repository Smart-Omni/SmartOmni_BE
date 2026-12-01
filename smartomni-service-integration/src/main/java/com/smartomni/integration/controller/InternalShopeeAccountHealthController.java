package com.smartomni.integration.controller;

import com.smartomni.common.dto.ApiResponse;
import com.smartomni.common.tenant.TenantContext;
import com.smartomni.integration.client.shopee.ShopeeAccountHealthClient;
import com.smartomni.integration.dto.shopee.ShopeeAccountHealthDto;
import com.smartomni.integration.entity.MarketplaceConnection;
import com.smartomni.integration.repository.MarketplaceConnectionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Service-to-service endpoint for smartomni-service-ai to read Shopee AccountHealth metrics.
 */
@RestController
@RequestMapping("/internal/integrations/shopee")
@RequiredArgsConstructor
public class InternalShopeeAccountHealthController {

    private final MarketplaceConnectionRepository connectionRepository;
    private final ShopeeAccountHealthClient accountHealthClient;

    @GetMapping("/account-health")
    @PreAuthorize("hasRole('INTERNAL_SERVICE')")
    public ApiResponse<ShopeeAccountHealthDto> getAccountHealth() {
        Long tenantId = TenantContext.getTenantId();
        var connOpt = connectionRepository.findFirstByTenantIdAndPlatformOrderByIdAsc(
                tenantId, MarketplaceConnection.Platform.SHOPEE);
        if (connOpt.isEmpty() || connOpt.get().getStatus() != MarketplaceConnection.ConnectionStatus.CONNECTED) {
            return ApiResponse.success(ShopeeAccountHealthDto.unavailable("Chưa kết nối shop Shopee đang hoạt động."));
        }
        return ApiResponse.success(accountHealthClient.fetchSnapshot(connOpt.get().getId()));
    }
}
