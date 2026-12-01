package com.smartomni.integration.service.tiktok;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartomni.common.dto.WebhookOrderPayload;
import com.smartomni.common.exception.BusinessException;
import com.smartomni.integration.dto.tiktok.TiktokOrderDetailResponse;
import com.smartomni.integration.dto.tiktok.TiktokWebhookPayload;
import com.smartomni.integration.service.catalog.CatalogMappingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("TiktokOrderIngestionService Unit Tests")
class TiktokOrderIngestionServiceTest {

    private static final Long TENANT_ID = 1L;
    private static final String ORDER_ID = "TT-ORDER-20261026-001";
    private static final Long CREATE_TIME = 1729900000L;

    @Mock
    private CatalogMappingService catalogMappingService;

    @Mock
    private RabbitTemplate rabbitTemplate;

    @Mock
    private com.smartomni.integration.client.tiktok.TiktokOrderClient orderClient;

    private ObjectMapper objectMapper;
    private TiktokOrderIngestionService ingestionService;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        ingestionService = new TiktokOrderIngestionService(catalogMappingService, rabbitTemplate, objectMapper, orderClient);
    }

    @Test
    @DisplayName("SKU chưa ánh xạ: vẫn tạo đơn, đặt SKU_UNMAPPED, không gán SKU khác; có platformUpdateTime")
    void ingestOrder_unmappedSkuIsFlaggedAndCarriesPlatformUpdateTime() {
        TiktokOrderDetailResponse order = TiktokOrderDetailResponse.builder()
                .orderId(ORDER_ID).orderStatus("AWAITING_SHIPMENT").createTime(CREATE_TIME).updateTime(1_800_000_123L)
                .lineItems(List.of(
                        TiktokOrderDetailResponse.LineItem.builder().id("L1").skuId("EXT-1").sellerSku("MAPPED").quantity(1).build(),
                        TiktokOrderDetailResponse.LineItem.builder().id("L2").skuId("EXT-2").sellerSku("UNKNOWN").quantity(1).build()))
                .build();
        when(catalogMappingService.findInternalSkuId(TENANT_ID, "tiktok_shop", "MAPPED")).thenReturn(Optional.of(11L));
        when(catalogMappingService.findInternalSkuId(TENANT_ID, "tiktok_shop", "UNKNOWN")).thenReturn(Optional.empty());
        when(catalogMappingService.findInternalSkuId(TENANT_ID, "tiktok_shop", "EXT-2")).thenReturn(Optional.empty());

        WebhookOrderPayload result = ingestionService.ingestOrder(TENANT_ID, order);

        assertEquals("SKU_UNMAPPED", result.getReconciliationReason());
        assertEquals(1_800_000_123L, result.getPlatformUpdateTime());
        assertEquals(11L, result.getItems().get(0).getSkuId());
        assertNull(result.getItems().get(1).getSkuId());
        verify(rabbitTemplate).convertAndSend("smartomni.order.exchange", "order.incoming", result);
    }

    @Test
    @DisplayName("Đơn đủ SKU không có reconciliationReason")
    void ingestOrder_fullyMappedHasNoReconciliationReason() {
        TiktokOrderDetailResponse order = TiktokOrderDetailResponse.builder()
                .orderId(ORDER_ID).orderStatus("AWAITING_SHIPMENT").createTime(CREATE_TIME)
                .lineItems(List.of(TiktokOrderDetailResponse.LineItem.builder().id("L1").sellerSku("MAPPED").quantity(1).build()))
                .build();
        when(catalogMappingService.findInternalSkuId(TENANT_ID, "tiktok_shop", "MAPPED")).thenReturn(Optional.of(11L));

        WebhookOrderPayload result = ingestionService.ingestOrder(TENANT_ID, order);

        assertNull(result.getReconciliationReason());
        assertNull(result.getPlatformUpdateTime());
        assertNull(result.getPlatformRtsTime());
        assertNull(result.getPlatformDeliveryTime());
    }

    @Test
    @DisplayName("Mốc thời gian giao hàng của order detail được chuyển sang payload (plan 4.3)")
    void ingestOrder_copiesDeliveryMilestones() {
        TiktokOrderDetailResponse order = TiktokOrderDetailResponse.builder()
                .orderId(ORDER_ID).orderStatus("DELIVERED").createTime(CREATE_TIME).updateTime(1_800_000_400L)
                .rtsTime(1_800_000_100L).collectionTime(1_800_000_200L).deliveryTime(1_800_000_300_000L)
                .lineItems(List.of())
                .build();

        WebhookOrderPayload result = ingestionService.ingestOrder(TENANT_ID, order);

        assertEquals("DELIVERED", result.getOrderStatus());
        assertEquals(1_800_000_100L, result.getPlatformRtsTime());
        assertEquals(1_800_000_200L, result.getPlatformCollectionTime());
        assertEquals(1_800_000_300L, result.getPlatformDeliveryTime(), "millis are normalized to seconds");
        assertNull(result.getPlatformCancelTime());
    }

    @Test
    @DisplayName("ORDER_STATUS_CHANGE: lấy chi tiết đơn qua Get Order Detail rồi ingest")
    void processOrderEvent_fetchesOrderDetail() throws Exception {
        com.smartomni.integration.entity.MarketplaceConnection connection = new com.smartomni.integration.entity.MarketplaceConnection();
        connection.setId(10L);
        TiktokOrderDetailResponse detail = TiktokOrderDetailResponse.builder()
                .orderId("5800000000000001").orderStatus("AWAITING_SHIPMENT").createTime(CREATE_TIME).updateTime(1_800_000_000L)
                .lineItems(List.of()).build();
        when(orderClient.getOrderDetails(10L, List.of("5800000000000001"))).thenReturn(List.of(detail));

        WebhookOrderPayload result = ingestionService.processOrderEvent(TENANT_ID, connection,
                objectMapper.readTree("{\"order_id\":\"5800000000000001\",\"order_status\":\"AWAITING_SHIPMENT\"}"));

        assertEquals("5800000000000001", result.getPlatformOrderId());
        assertEquals(1_800_000_000L, result.getPlatformUpdateTime());
        verify(rabbitTemplate).convertAndSend("smartomni.order.exchange", "order.incoming", result);
    }

    @Test
    @DisplayName("ORDER_STATUS_CHANGE thiếu order_id là lỗi 400; đơn chưa có trên sàn là 503")
    void processOrderEvent_rejectsMissingIdAndReportsMissingOrderAsTransient() throws Exception {
        com.smartomni.integration.entity.MarketplaceConnection connection = new com.smartomni.integration.entity.MarketplaceConnection();
        connection.setId(10L);

        BusinessException missing = assertThrows(BusinessException.class,
                () -> ingestionService.processOrderEvent(TENANT_ID, connection, objectMapper.readTree("{}")));
        assertEquals("INVALID_PAYLOAD", missing.getErrorCode());

        when(orderClient.getOrderDetails(10L, List.of("X"))).thenReturn(List.of());
        BusinessException notReady = assertThrows(BusinessException.class,
                () -> ingestionService.processOrderEvent(TENANT_ID, connection, objectMapper.readTree("{\"order_id\":\"X\"}")));
        assertEquals(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, notReady.getHttpStatus());
        verifyNoInteractions(rabbitTemplate);
    }

    @Test
    @DisplayName("Chuyển đổi order thành công, map SKU chuẩn xác, trích xuất imageUrl và publish vào RabbitMQ")
    void ingestOrder_success_allSkusMapped() {
        // Line items
        TiktokOrderDetailResponse.LineItem item1 = TiktokOrderDetailResponse.LineItem.builder()
                .id("ITEM-01")
                .skuId("EXT-SKU-100")
                .sellerSku("SELLER-SKU-100")
                .productName("Áo thun SmartOmni")
                .skuImage("https://p16-tiktokcdn.com/item1.jpg")
                .quantity(2)
                .salePrice(new BigDecimal("150000"))
                .build();

        TiktokOrderDetailResponse.LineItem item2 = TiktokOrderDetailResponse.LineItem.builder()
                .id("ITEM-02")
                .skuId("EXT-SKU-200")
                .sellerSku(null) // Chỉ có skuId
                .productName("Quần jean SmartOmni")
                .skuImage(null) // Fallback qua catalogMappingService.findImageUrl
                .quantity(1)
                .salePrice(new BigDecimal("350000"))
                .build();

        TiktokOrderDetailResponse order = TiktokOrderDetailResponse.builder()
                .orderId(ORDER_ID)
                .orderStatus("AWAITING_SHIPMENT")
                .createTime(CREATE_TIME)
                .payment(TiktokOrderDetailResponse.Payment.builder()
                        .totalAmount(new BigDecimal("650000"))
                        .build())
                .recipientAddress(TiktokOrderDetailResponse.RecipientAddress.builder()
                        .name("Nguyen Van A")
                        .phoneNumber("0912345678")
                        .fullAddress("123 Nguyen Trai, Quan 1, TP Ho Chi Minh")
                        .build())
                .lineItems(List.of(item1, item2))
                .build();

        // Mock mapping
        when(catalogMappingService.findInternalSkuId(TENANT_ID, "tiktok_shop", "SELLER-SKU-100"))
                .thenReturn(Optional.of(1001L));
        when(catalogMappingService.findInternalSkuId(TENANT_ID, "tiktok_shop", "EXT-SKU-200"))
                .thenReturn(Optional.of(1002L));
        when(catalogMappingService.findImageUrl(TENANT_ID, "tiktok_shop", "EXT-SKU-200"))
                .thenReturn(Optional.of("https://p16-tiktokcdn.com/fallback-item2.jpg"));

        // Execute
        WebhookOrderPayload result = ingestionService.ingestOrder(TENANT_ID, order);

        // Assertions
        assertNotNull(result);
        assertEquals(TENANT_ID, result.getTenantId());
        assertEquals("TIKTOK_SHOP", result.getPlatform());
        assertEquals(ORDER_ID, result.getPlatformOrderId());
        assertEquals("AWAITING_SHIPMENT", result.getOrderStatus());
        assertEquals("Nguyen Van A", result.getCustomerName());
        assertEquals("0912345678", result.getCustomerPhone());
        assertEquals("123 Nguyen Trai, Quan 1, TP Ho Chi Minh", result.getShippingAddress());
        assertEquals(new BigDecimal("650000"), result.getTotalAmount());
        assertEquals(CREATE_TIME, result.getCreateTime());
        assertEquals(Instant.ofEpochSecond(CREATE_TIME), result.getCreatedAt());

        assertEquals(2, result.getItems().size());
        assertEquals(1001L, result.getItems().get(0).getSkuId());
        assertEquals("SELLER-SKU-100", result.getItems().get(0).getSellerSku());
        assertEquals(2, result.getItems().get(0).getQuantity());
        assertEquals(new BigDecimal("150000"), result.getItems().get(0).getUnitPrice());
        assertEquals("https://p16-tiktokcdn.com/item1.jpg", result.getItems().get(0).getImageUrl());

        assertEquals(1002L, result.getItems().get(1).getSkuId());
        assertEquals("EXT-SKU-200", result.getItems().get(1).getExternalSkuId());
        assertEquals(1, result.getItems().get(1).getQuantity());
        assertEquals("https://p16-tiktokcdn.com/fallback-item2.jpg", result.getItems().get(1).getImageUrl());

        // Verify RabbitTemplate call
        ArgumentCaptor<WebhookOrderPayload> payloadCaptor = ArgumentCaptor.forClass(WebhookOrderPayload.class);
        verify(rabbitTemplate).convertAndSend(
                eq(TiktokOrderIngestionService.ORDER_EXCHANGE),
                eq(TiktokOrderIngestionService.ORDER_ROUTING_KEY),
                payloadCaptor.capture()
        );
        assertEquals(ORDER_ID, payloadCaptor.getValue().getPlatformOrderId());
    }

    @Test
    @DisplayName("Xử lý gracefully khi SKU chưa được ánh xạ (skuId là null, log warn và không throw exception)")
    void ingestOrder_gracefulHandling_whenSkuUnmapped() {
        TiktokOrderDetailResponse.LineItem unmappedItem = TiktokOrderDetailResponse.LineItem.builder()
                .id("ITEM-UNMAPPED")
                .skuId("EXT-UNKNOWN")
                .sellerSku("SELLER-UNKNOWN")
                .productName("Sản phẩm chưa link")
                .quantity(1)
                .salePrice(new BigDecimal("99000"))
                .build();

        TiktokOrderDetailResponse order = TiktokOrderDetailResponse.builder()
                .orderId(ORDER_ID)
                .orderStatus("AWAITING_SHIPMENT")
                .createTime(CREATE_TIME)
                .lineItems(List.of(unmappedItem))
                .build();

        // CatalogMappingService returns empty
        when(catalogMappingService.findInternalSkuId(anyLong(), anyString(), anyString()))
                .thenReturn(Optional.empty());

        // Execute: should NOT throw exception
        WebhookOrderPayload result = ingestionService.ingestOrder(TENANT_ID, order);

        assertNotNull(result);
        assertEquals(1, result.getItems().size());
        assertNull(result.getItems().get(0).getSkuId(), "skuId phải là null khi chưa ánh xạ");
        assertEquals("SELLER-UNKNOWN", result.getItems().get(0).getSellerSku());
        assertEquals("EXT-UNKNOWN", result.getItems().get(0).getExternalSkuId());

        // Message still published to RabbitMQ
        verify(rabbitTemplate).convertAndSend(
                eq(TiktokOrderIngestionService.ORDER_EXCHANGE),
                eq(TiktokOrderIngestionService.ORDER_ROUTING_KEY),
                any(WebhookOrderPayload.class)
        );
    }

    @Test
    @DisplayName("Xử lý Webhook payload sự kiện ORDER_STATUS_CHANGE thành công")
    void processOrderWebhook_success() throws Exception {
        String jsonWebhookData = """
                {
                    "order_id": "TT-ORDER-WEBHOOK-99",
                    "order_status": "AWAITING_SHIPMENT",
                    "create_time": 1729905000,
                    "payment": {
                        "total_amount": 250000
                    },
                    "recipient_address": {
                        "name": "Tran Van B",
                        "phone_number": "0987654321",
                        "address_line1": "456 Le Loi",
                        "city": "Da Nang"
                    },
                    "line_items": [
                        {
                            "id": "LI-01",
                            "sku_id": "EXT-SKU-99",
                            "seller_sku": "SELLER-SKU-99",
                            "product_name": "Non bao hiem",
                            "sku_image": "https://p16-tiktokcdn.com/webhook-item.jpg",
                            "quantity": 1,
                            "sale_price": 250000
                        }
                    ]
                }
                """;

        JsonNode dataNode = objectMapper.readTree(jsonWebhookData);
        TiktokWebhookPayload webhookPayload = TiktokWebhookPayload.builder()
                .ttsNotificationId("TTS-NOTIF-001")
                .type(1)
                .shopId("TEST_SHOP_1")
                .timestamp(1729905010L)
                .data(dataNode)
                .build();

        when(catalogMappingService.findInternalSkuId(TENANT_ID, "tiktok_shop", "SELLER-SKU-99"))
                .thenReturn(Optional.of(888L));

        WebhookOrderPayload result = ingestionService.processOrderWebhook(TENANT_ID, webhookPayload);

        assertNotNull(result);
        assertEquals("TT-ORDER-WEBHOOK-99", result.getPlatformOrderId());
        assertEquals("Tran Van B", result.getCustomerName());
        assertEquals("456 Le Loi, Da Nang", result.getShippingAddress());
        assertEquals(1, result.getItems().size());
        assertEquals(888L, result.getItems().get(0).getSkuId());
        assertEquals("https://p16-tiktokcdn.com/webhook-item.jpg", result.getItems().get(0).getImageUrl());

        verify(rabbitTemplate).convertAndSend(
                eq(TiktokOrderIngestionService.ORDER_EXCHANGE),
                eq(TiktokOrderIngestionService.ORDER_ROUTING_KEY),
                any(WebhookOrderPayload.class)
        );
    }

    @Test
    @DisplayName("Ném BusinessException khi orderId rỗng hoặc tenantId không hợp lệ")
    void ingestOrder_throwsException_whenInvalidArguments() {
        // Invalid tenantId
        assertThrows(BusinessException.class, () ->
                ingestionService.ingestOrder((Long) null, TiktokOrderDetailResponse.builder().orderId("123").build())
        );

        // Missing order_id
        assertThrows(BusinessException.class, () ->
                ingestionService.ingestOrder(TENANT_ID, TiktokOrderDetailResponse.builder().orderId(null).build())
        );
    }

    @Test
    @DisplayName("Ném BusinessException khi RabbitMQ publish thất bại")
    void ingestOrder_throwsException_whenRabbitFails() {
        TiktokOrderDetailResponse order = TiktokOrderDetailResponse.builder()
                .orderId(ORDER_ID)
                .orderStatus("AWAITING_SHIPMENT")
                .createTime(CREATE_TIME)
                .build();

        doThrow(new AmqpException("Broker connection refused"))
                .when(rabbitTemplate).convertAndSend(anyString(), anyString(), any(Object.class));

        BusinessException exception = assertThrows(BusinessException.class, () ->
                ingestionService.ingestOrder(TENANT_ID, order)
        );

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, exception.getHttpStatus());
        assertEquals("QUEUE_PUBLISH_FAILED", exception.getErrorCode());
    }

    @Test
    @DisplayName("Map cancellation_initiator (fallback cancel_user) và cancel_reason sang WebhookOrderPayload")
    void ingestOrder_mapsCancellationInitiatorAndCancelReason() {
        TiktokOrderDetailResponse orderWithInitiator = TiktokOrderDetailResponse.builder()
                .orderId(ORDER_ID)
                .orderStatus("CANCELLED")
                .createTime(CREATE_TIME)
                .cancellationInitiator("buyer")
                .cancelUser("system")
                .cancelReason("CHANGED_MIND")
                .build();

        WebhookOrderPayload payloadWithInitiator = ingestionService.ingestOrder(TENANT_ID, orderWithInitiator);
        assertEquals("BUYER", payloadWithInitiator.getCancelBy());
        assertEquals("CHANGED_MIND", payloadWithInitiator.getCancelReason());

        TiktokOrderDetailResponse orderWithCancelUserFallback = TiktokOrderDetailResponse.builder()
                .orderId(ORDER_ID)
                .orderStatus("CANCELLED")
                .createTime(CREATE_TIME)
                .cancellationInitiator(null)
                .cancelUser("seller")
                .cancelReason("OUT_OF_STOCK")
                .build();

        WebhookOrderPayload payloadWithFallback = ingestionService.ingestOrder(TENANT_ID, orderWithCancelUserFallback);
        assertEquals("SELLER", payloadWithFallback.getCancelBy());
        assertEquals("OUT_OF_STOCK", payloadWithFallback.getCancelReason());
    }

    @Test
    @DisplayName("Map rts_sla_time sang slaDeadlineEpochSec trên WebhookOrderPayload")
    void ingestOrder_mapsRtsSlaTime() {
        long rtsSlaEpoch = CREATE_TIME + 48 * 3600L;
        TiktokOrderDetailResponse order = TiktokOrderDetailResponse.builder()
                .orderId(ORDER_ID)
                .orderStatus("AWAITING_SHIPMENT")
                .createTime(CREATE_TIME)
                .rtsSlaTime(rtsSlaEpoch)
                .build();

        WebhookOrderPayload payload = ingestionService.ingestOrder(TENANT_ID, order);
        assertEquals(rtsSlaEpoch, payload.getSlaDeadlineEpochSec());
    }
}
