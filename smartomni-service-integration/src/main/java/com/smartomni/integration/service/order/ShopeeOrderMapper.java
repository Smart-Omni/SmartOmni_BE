package com.smartomni.integration.service.order;

import com.smartomni.common.dto.WebhookOrderPayload;
import com.smartomni.integration.client.shopee.ShopeeOrderClient;
import com.smartomni.integration.client.shopee.ShopeeOrderClient.OrderItemDetail;
import com.smartomni.integration.client.shopee.ShopeeOrderClient.ShopeeOrderDetail;
import com.smartomni.integration.service.catalog.CatalogMappingStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Slf4j
@Component
@RequiredArgsConstructor
public class ShopeeOrderMapper {

    private final CatalogMappingStore store;

    /** Reconciliation reason when a line item has no SmartOmni SKU (same value as the TikTok ingestion). */
    public static final String RECONCILIATION_SKU_UNMAPPED = "SKU_UNMAPPED";

    /**
     * Converts a Shopee order detail into the shared order message ({@link WebhookOrderPayload}, snake_case).
     * The status is the RAW Shopee status: mapping happens only in order-service ({@code ShopeeOrderStatusMapper}).
     */
    @Transactional(readOnly = true)
    public WebhookOrderPayload toPayload(Long tenantId, Long connectionId, ShopeeOrderDetail order) {
        String customerName = null;
        String customerPhone = null;
        String fullAddress = null;

        if (order.recipientAddress() != null) {
            customerName = order.recipientAddress().name();
            customerPhone = order.recipientAddress().phone();
            fullAddress = order.recipientAddress().fullAddress();
        }
        if (customerName == null || customerName.isBlank()) {
            customerName = order.buyerUsername();
        }

        List<WebhookOrderPayload.OrderItemPayload> itemPayloads = new ArrayList<>();
        boolean unmappedSku = false;
        if (order.items() != null && !order.items().isEmpty()) {
            if (tenantId != null) {
                store.applyRlsContext(tenantId, "tenant_admin");
            }
            for (OrderItemDetail item : order.items()) {
                Long resolvedSkuId = resolveSkuId(connectionId, item);
                if (resolvedSkuId == null) {
                    unmappedSku = true;
                }

                String skuCode = (item.modelSku() != null && !item.modelSku().isBlank())
                        ? item.modelSku()
                        : item.itemSku();

                String externalSkuId = String.valueOf(item.modelId() != 0 ? item.modelId() : item.itemId());

                BigDecimal origPrice = item.originalPrice() != null ? item.originalPrice() : item.discountedPrice();
                BigDecimal discPrice = item.discountedPrice() != null ? item.discountedPrice() : origPrice;
                BigDecimal qty = BigDecimal.valueOf(item.quantityPurchased());
                BigDecimal lineSellerDiscount = origPrice != null && discPrice != null
                        ? origPrice.subtract(discPrice).max(BigDecimal.ZERO).multiply(qty)
                        : BigDecimal.ZERO;
                BigDecimal lineMerch = discPrice != null ? discPrice.multiply(qty) : BigDecimal.ZERO;

                itemPayloads.add(WebhookOrderPayload.OrderItemPayload.builder()
                        .skuId(resolvedSkuId)
                        .sellerSku(skuCode)
                        .externalSkuId(externalSkuId)
                        .productName(item.itemName() + (item.modelName() != null && !item.modelName().isBlank() ? " - " + item.modelName() : ""))
                        .quantity(item.quantityPurchased())
                        .unitPrice(discPrice)
                        .originalPrice(origPrice)
                        .sellerDiscount(lineSellerDiscount)
                        .platformDiscount(BigDecimal.ZERO)
                        .merchandiseValue(lineMerch)
                        .build());
            }
        }

        BigDecimal orderOriginalProductPrice = itemPayloads.stream()
                .map(i -> i.getOriginalPrice() != null && i.getQuantity() != null
                        ? i.getOriginalPrice().multiply(BigDecimal.valueOf(i.getQuantity()))
                        : BigDecimal.ZERO)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal orderMerchandiseValue = itemPayloads.stream()
                .map(i -> i.getMerchandiseValue() != null ? i.getMerchandiseValue() : BigDecimal.ZERO)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal orderSellerDiscount = orderOriginalProductPrice.subtract(orderMerchandiseValue).max(BigDecimal.ZERO);

        return WebhookOrderPayload.builder()
                .tenantId(tenantId)
                .connectionId(connectionId)
                .platform("SHOPEE")
                .platformOrderId(order.orderSn())
                .orderStatus(order.orderStatus())
                .customerName(customerName)
                .customerPhone(customerPhone)
                .shippingAddress(fullAddress)
                .totalAmount(order.totalAmount())
                .originalProductPrice(orderOriginalProductPrice)
                .sellerDiscount(orderSellerDiscount)
                .platformDiscount(BigDecimal.ZERO)
                .merchandiseValue(orderMerchandiseValue)
                .createTime(order.createTime())
                .platformUpdateTime(order.updateTime())
                .slaDeadlineEpochSec(order.shipByDate())
                .cancelBy(normalizeCancelBy(order.cancelBy()))
                .cancelReason(firstNonBlank(order.cancelReason(), order.buyerCancelReason()))
                .reconciliationReason(unmappedSku ? RECONCILIATION_SKU_UNMAPPED : null)
                .items(itemPayloads)
                .build();
    }

    private static String normalizeCancelBy(String cancelBy) {
        if (cancelBy == null || cancelBy.isBlank()) {
            return null;
        }
        return cancelBy.trim().toUpperCase(java.util.Locale.ROOT);
    }

    private static String firstNonBlank(String primary, String fallback) {
        if (primary != null && !primary.isBlank()) {
            return primary.trim();
        }
        if (fallback != null && !fallback.isBlank()) {
            return fallback.trim();
        }
        return null;
    }

    private Long resolveSkuId(Long connectionId, OrderItemDetail item) {
        String externalSkuId = String.valueOf(item.modelId() != 0 ? item.modelId() : item.itemId());

        // 1. Try finding by marketplace link
        Optional<CatalogMappingStore.LinkRef> link = store.findLinkByExternalSku(connectionId, externalSkuId);
        if (link.isPresent()) {
            return link.get().skuId();
        }

        // 2. Try finding by model_sku
        if (item.modelSku() != null && !item.modelSku().isBlank()) {
            Optional<CatalogMappingStore.SkuRef> sku = store.findSkuByCode(item.modelSku());
            if (sku.isPresent()) {
                return sku.get().id();
            }
        }

        // 3. Try finding by item_sku
        if (item.itemSku() != null && !item.itemSku().isBlank()) {
            Optional<CatalogMappingStore.SkuRef> sku = store.findSkuByCode(item.itemSku());
            if (sku.isPresent()) {
                return sku.get().id();
            }
        }

        log.warn("Could not resolve internal SKU for Shopee item: itemId={}, modelId={}, sku={}",
                item.itemId(), item.modelId(), item.modelSku());
        return null;
    }
}
