package com.smartomni.integration.service.order;

import com.smartomni.common.dto.WebhookOrderPayload;
import com.smartomni.common.exception.BusinessException;
import com.smartomni.integration.client.shopee.ShopeeApiException;
import com.smartomni.integration.client.shopee.ShopeeOrderClient;
import com.smartomni.integration.client.shopee.ShopeeOrderClient.ShopeeOrderDetail;
import com.smartomni.integration.config.RabbitMQConfig;
import com.smartomni.integration.entity.MarketplaceConnection;
import com.smartomni.integration.service.finance.MarketplaceFinanceSyncService;
import com.smartomni.integration.service.shopee.ShopeeTenantConnections;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads one order from Shopee on demand and publishes it through the normal order ingestion queue,
 * so a loyalty claim on a completed Shopee order that has not been synced yet can still be verified.
 */
@Slf4j
@Service
public class ShopeeOrderRefreshService {

    private final ShopeeTenantConnections connections;
    private final ShopeeOrderClient orderClient;
    private final ShopeeOrderMapper orderMapper;
    private final RabbitTemplate rabbitTemplate;
    private final MarketplaceFinanceSyncService financeSyncService;

    public ShopeeOrderRefreshService(ShopeeTenantConnections connections,
                                     ShopeeOrderClient orderClient,
                                     ShopeeOrderMapper orderMapper,
                                     RabbitTemplate rabbitTemplate) {
        this(connections, orderClient, orderMapper, rabbitTemplate, null);
    }

    @Autowired
    public ShopeeOrderRefreshService(ShopeeTenantConnections connections,
                                     ShopeeOrderClient orderClient,
                                     ShopeeOrderMapper orderMapper,
                                     RabbitTemplate rabbitTemplate,
                                     @Autowired(required = false) MarketplaceFinanceSyncService financeSyncService) {
        this.connections = connections;
        this.orderClient = orderClient;
        this.orderMapper = orderMapper;
        this.rabbitTemplate = rabbitTemplate;
        this.financeSyncService = financeSyncService;
    }

    /** {@code outcome}: FOUND (with {@code orderStatus}), NOT_FOUND, NOT_CONNECTED or UNAVAILABLE. */
    public Map<String, String> refresh(Long tenantId, String platformOrderId) {
        if (tenantId == null || platformOrderId == null || platformOrderId.isBlank()) {
            return result("NOT_FOUND", null);
        }
        MarketplaceConnection connection;
        try {
            connection = connections.connected(tenantId);
        } catch (BusinessException e) {
            return result("NOT_CONNECTED", null);
        }
        String orderSn = platformOrderId.trim();
        List<ShopeeOrderDetail> details;
        try {
            details = orderClient.getOrderDetail(connection.getId(), List.of(orderSn));
        } catch (ShopeeApiException e) {
            log.warn("Shopee order detail failed for tenant={} order={}: {}", tenantId, orderSn, e.getMessage());
            boolean clientError = !e.isTransientFailure()
                    && (e.getHttpStatus() >= 400 && e.getHttpStatus() < 500
                    || "error_not_found".equalsIgnoreCase(e.getErrorCode())
                    || "error_param".equalsIgnoreCase(e.getErrorCode()));
            return result(clientError ? "NOT_FOUND" : "UNAVAILABLE", null);
        } catch (RuntimeException e) {
            log.warn("Shopee order detail failed for tenant={} order={}: {}", tenantId, orderSn, e.getMessage());
            return result("UNAVAILABLE", null);
        }
        if (details == null || details.isEmpty()) {
            return result("NOT_FOUND", null);
        }
        ShopeeOrderDetail detail = details.stream()
                .filter(d -> d != null && orderSn.equalsIgnoreCase(d.orderSn()))
                .findFirst()
                .orElse(null);
        if (detail == null) {
            return result("NOT_FOUND", null);
        }
        try {
            WebhookOrderPayload payload = orderMapper.toPayload(tenantId, connection.getId(), detail);
            rabbitTemplate.convertAndSend(RabbitMQConfig.ORDER_EXCHANGE, "order.incoming", payload);
            if (financeSyncService != null) {
                financeSyncService.syncShopeeOrderFinance(connection, detail.orderSn(), detail.orderStatus());
            }
        } catch (RuntimeException e) {
            log.warn("Could not ingest refreshed Shopee order tenant={} order={}: {}", tenantId, orderSn, e.getMessage());
            return result("UNAVAILABLE", detail.orderStatus());
        }
        return result("FOUND", detail.orderStatus());
    }

    private static Map<String, String> result(String outcome, String orderStatus) {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("outcome", outcome);
        map.put("orderStatus", orderStatus);
        return map;
    }
}
