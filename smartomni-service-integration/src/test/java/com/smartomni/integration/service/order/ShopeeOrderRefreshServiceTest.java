package com.smartomni.integration.service.order;

import com.smartomni.common.dto.WebhookOrderPayload;
import com.smartomni.common.exception.BusinessException;
import com.smartomni.integration.client.shopee.ShopeeApiException;
import com.smartomni.integration.client.shopee.ShopeeOrderClient;
import com.smartomni.integration.client.shopee.ShopeeOrderClient.ShopeeOrderDetail;
import com.smartomni.integration.config.RabbitMQConfig;
import com.smartomni.integration.entity.MarketplaceConnection;
import com.smartomni.integration.service.shopee.ShopeeTenantConnections;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ShopeeOrderRefreshServiceTest {

    private final ShopeeTenantConnections connections = mock(ShopeeTenantConnections.class);
    private final ShopeeOrderClient orderClient = mock(ShopeeOrderClient.class);
    private final ShopeeOrderMapper orderMapper = mock(ShopeeOrderMapper.class);
    private final RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);
    private final ShopeeOrderRefreshService service =
            new ShopeeOrderRefreshService(connections, orderClient, orderMapper, rabbitTemplate);

    private static MarketplaceConnection conn() {
        MarketplaceConnection c = new MarketplaceConnection();
        c.setId(20L);
        c.setTenantId(1L);
        c.setPlatform(MarketplaceConnection.Platform.SHOPEE);
        c.setStatus(MarketplaceConnection.ConnectionStatus.CONNECTED);
        return c;
    }

    @Test
    void refreshesCompletedOrderAndPublishesToQueue() {
        MarketplaceConnection c = conn();
        ShopeeOrderDetail detail = new ShopeeOrderDetail("2611SP001", "COMPLETED", "VND",
                BigDecimal.valueOf(250000), "buyer", 1001L, null, List.of(), null, 1000L, 2000L,
                null, null, null, null);
        WebhookOrderPayload payload = WebhookOrderPayload.builder()
                .tenantId(1L).connectionId(20L).platform("SHOPEE").platformOrderId("2611SP001").orderStatus("COMPLETED").build();

        when(connections.connected(1L)).thenReturn(c);
        when(orderClient.getOrderDetail(20L, List.of("2611SP001"))).thenReturn(List.of(detail));
        when(orderMapper.toPayload(1L, 20L, detail)).thenReturn(payload);

        Map<String, String> res = service.refresh(1L, " 2611SP001 ");

        assertThat(res).containsEntry("outcome", "FOUND").containsEntry("orderStatus", "COMPLETED");
        verify(rabbitTemplate).convertAndSend(RabbitMQConfig.ORDER_EXCHANGE, "order.incoming", payload);
    }

    @Test
    void returnsNotConnectedWhenShopeeMissing() {
        when(connections.connected(1L)).thenThrow(new BusinessException("not connected", HttpStatus.CONFLICT, "SHOPEE_NOT_CONNECTED"));

        Map<String, String> res = service.refresh(1L, "2611SP001");

        assertThat(res).containsEntry("outcome", "NOT_CONNECTED");
        verifyNoInteractions(orderClient, rabbitTemplate);
    }

    @Test
    void returnsNotFoundAndUnavailableOnApiErrors() {
        when(connections.connected(1L)).thenReturn(conn());
        when(orderClient.getOrderDetail(20L, List.of("UNKNOWN"))).thenReturn(List.of());
        assertThat(service.refresh(1L, "UNKNOWN")).containsEntry("outcome", "NOT_FOUND");

        when(orderClient.getOrderDetail(20L, List.of("TIMEOUT")))
                .thenThrow(ShopeeApiException.transport("timeout"));
        assertThat(service.refresh(1L, "TIMEOUT")).containsEntry("outcome", "UNAVAILABLE");
    }
}
