package com.smartomni.integration.service.finance;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartomni.common.dto.OrderFinanceSnapshotRequest;
import com.smartomni.integration.client.order.OrderServiceClient;
import com.smartomni.integration.client.shopee.ShopeeFinanceClient;
import com.smartomni.integration.client.shopee.ShopeeFinanceClient.EscrowAnalyticsDetail;
import com.smartomni.integration.client.tiktok.TiktokFinanceClient;
import com.smartomni.integration.entity.MarketplaceConnection;
import com.smartomni.integration.service.tiktok.TiktokShopApiExecutor;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MarketplaceFinanceSyncServiceTest {

    @Test
    void syncTiktokOrderFinanceMapsStatementTransactionToSnapshot() throws Exception {
        ShopeeFinanceClient shopeeClient = mock(ShopeeFinanceClient.class);
        TiktokShopApiExecutor executor = mock(TiktokShopApiExecutor.class);
        ObjectMapper mapper = new ObjectMapper();
        when(executor.call(22L, "GET", "/finance/202501/orders/TT-100/statement_transactions", Map.of(), null))
                .thenReturn(mapper.readTree("""
                        {
                          "order_id": "TT-100",
                          "statement_transactions": [{
                            "order_id": "TT-100",
                            "transaction_id": "TXN-TT-100",
                            "statement_id": "ST-20261127",
                            "statement_time": 1795737600,
                            "status": "SETTLED",
                            "estimated": false,
                            "currency": "VND",
                            "revenue_amount": "200000",
                            "fee_and_tax_amount": "-18625",
                            "shipping_cost_amount": "-25000",
                            "adjustment_amount": "0",
                            "settlement_amount": "156375",
                            "revenue_breakdown": {
                              "gross_sales_amount": "200000",
                              "seller_discount_amount": "0",
                              "platform_discount_amount": "0",
                              "customer_refund_amount": "0"
                            },
                            "fee_tax_breakdown": {
                              "platform_commission_amount": "-6000",
                              "service_fee_amount": "-4000",
                              "transaction_fee_amount": "-5625",
                              "tax_amount": "-3000"
                            },
                            "shipping_cost_breakdown": {
                              "customer_shipping_fee_amount": "25000",
                              "actual_shipping_fee_amount": "-30000",
                              "shipping_fee_subsidy_amount": "0",
                              "seller_shipping_discount_amount": "0",
                              "return_shipping_fee_amount": "-20000"
                            }
                          }]
                        }
                        """));
        OrderServiceClient orderClient = mock(OrderServiceClient.class);
        MarketplaceFinanceSyncService syncService = new MarketplaceFinanceSyncService(
                shopeeClient, new TiktokFinanceClient(executor, mapper), orderClient);

        MarketplaceConnection conn = new MarketplaceConnection();
        conn.setId(22L);
        conn.setTenantId(5L);

        syncService.syncTiktokOrderFinance(conn, "TT-100");

        ArgumentCaptor<OrderFinanceSnapshotRequest> cap = ArgumentCaptor.forClass(OrderFinanceSnapshotRequest.class);
        verify(orderClient).upsertFinanceSnapshot(cap.capture());
        OrderFinanceSnapshotRequest req = cap.getValue();
        assertEquals(5L, req.getTenantId());
        assertEquals(22L, req.getConnectionId());
        assertEquals("TIKTOK_SHOP", req.getPlatform());
        assertEquals("SETTLED", req.getSettlementStatus());
        assertEquals(new BigDecimal("15625"), req.getPlatformFees());
        assertEquals(new BigDecimal("3000"), req.getTaxAmount());
        assertEquals(BigDecimal.ZERO, req.getOtherAdjustments());
        assertEquals(new BigDecimal("5000"), req.getSellerShippingCost());
        assertEquals(new BigDecimal("20000"), req.getReverseShippingFee());
        assertEquals(new BigDecimal("156375"), req.getSellerSettlement());
    }

    @Test
    void syncTiktokOrderFinanceMapsOfficialNestedVnBreakdownAndIgnoresPositiveAdjustmentCredit() throws Exception {
        ShopeeFinanceClient shopeeClient = mock(ShopeeFinanceClient.class);
        TiktokShopApiExecutor executor = mock(TiktokShopApiExecutor.class);
        ObjectMapper mapper = new ObjectMapper();
        when(executor.call(22L, "GET", "/finance/202501/orders/TT-200/statement_transactions", Map.of(), null))
                .thenReturn(mapper.readTree("""
                        {
                          "order_id": "TT-200",
                          "statement_transactions": [{
                            "id": "TXN-TT-200",
                            "order_id": "TT-200",
                            "statement_id": "ST-20261129",
                            "statement_time": 1795824000,
                            "status": "SETTLED",
                            "estimated": false,
                            "currency": "VND",
                            "revenue_amount": "280000",
                            "fee_and_tax_amount": "-36400",
                            "shipping_cost_amount": "-5000",
                            "adjustment_amount": "5000",
                            "settlement_amount": "243600",
                            "revenue_breakdown": {
                              "subtotal_before_discount_amount": "300000",
                              "seller_discount_amount": "-20000",
                              "platform_discount_amount": "10000",
                              "refund_subtotal_before_discount_amount": "0"
                            },
                            "fee_tax_breakdown": {
                              "fee": {
                                "platform_commission_amount": "-11200",
                                "transaction_fee_amount": "-18000",
                                "order_processing_fee_amount": "-3000",
                                "sfp_service_fee_amount": "0"
                              },
                              "tax": {
                                "vat_amount": "-2800",
                                "pit_amount": "-1400"
                              }
                            },
                            "shipping_cost_breakdown": {
                              "customer_paid_shipping_fee_amount": "20000",
                              "actual_shipping_fee_amount": "-25000",
                              "shipping_fee_subsidy_amount": "0",
                              "seller_shipping_discount_amount": "-5000",
                              "return_shipping_fee_amount": "0"
                            }
                          }]
                        }
                        """));
        OrderServiceClient orderClient = mock(OrderServiceClient.class);
        MarketplaceFinanceSyncService syncService = new MarketplaceFinanceSyncService(
                shopeeClient, new TiktokFinanceClient(executor, mapper), orderClient);

        MarketplaceConnection conn = new MarketplaceConnection();
        conn.setId(22L);
        conn.setTenantId(5L);

        syncService.syncTiktokOrderFinance(conn, "TT-200");

        ArgumentCaptor<OrderFinanceSnapshotRequest> cap = ArgumentCaptor.forClass(OrderFinanceSnapshotRequest.class);
        verify(orderClient).upsertFinanceSnapshot(cap.capture());
        OrderFinanceSnapshotRequest req = cap.getValue();
        // platformFees = 11200 + 18000 + 3000 = 32200
        assertEquals(new BigDecimal("32200"), req.getPlatformFees());
        assertEquals(new BigDecimal("3000"), req.getServiceFee());
        // positive adjustment_amount (+5000) is a seller credit, NOT added to otherAdjustments; tax (2800 + 1400 = 4200) is stored in taxAmount
        assertEquals(new BigDecimal("4200"), req.getTaxAmount());
        assertEquals(BigDecimal.ZERO, req.getOtherAdjustments());
        assertEquals(new BigDecimal("5000"), req.getSellerShippingCost());
        assertEquals(new BigDecimal("290000"), req.getBuyerPayment());
        assertEquals(new BigDecimal("243600"), req.getSellerSettlement());
    }

    @Test
    void syncTiktokStatementsAndUnsettledBackfillsBothSources() throws Exception {
        ShopeeFinanceClient shopeeClient = mock(ShopeeFinanceClient.class);
        TiktokShopApiExecutor executor = mock(TiktokShopApiExecutor.class);
        ObjectMapper mapper = new ObjectMapper();
        when(executor.call(eq(22L), eq("GET"), eq("/finance/202309/statements"), anyMap(), isNull()))
                .thenReturn(mapper.readTree("""
                        { "next_page_token": "", "total_count": 1, "statements": [{ "id": "ST-20261129", "statement_time": 1795824000, "payment_status": "PAID", "currency": "VND", "settlement_amount": "238600", "order_count": 1 }] }
                        """));
        when(executor.call(eq(22L), eq("GET"), eq("/finance/202501/statements/ST-20261129/statement_transactions"), anyMap(), isNull()))
                .thenReturn(mapper.readTree("""
                        { "next_page_token": "", "total_count": 1, "statement_transactions": [{ "id": "TXN-1", "order_id": "TT-1", "statement_id": "ST-20261129", "status": "SETTLED", "estimated": false, "currency": "VND", "settlement_amount": "238600" }] }
                        """));
        when(executor.call(eq(22L), eq("GET"), eq("/finance/202507/orders/unsettled"), anyMap(), isNull()))
                .thenReturn(mapper.readTree("""
                        { "next_page_token": "", "total_count": 1, "transactions": [{ "id": "TXN-2", "order_id": "TT-2", "currency": "VND", "est_settlement_amount": "150000" }] }
                        """));

        OrderServiceClient orderClient = mock(OrderServiceClient.class);
        MarketplaceFinanceSyncService syncService = new MarketplaceFinanceSyncService(
                shopeeClient, new TiktokFinanceClient(executor, mapper), orderClient);
        MarketplaceConnection conn = new MarketplaceConnection();
        conn.setId(22L);
        conn.setTenantId(5L);

        var summary = syncService.syncTiktokStatementsAndUnsettled(conn, null, null);
        assertEquals(1, summary.settledSynced());
        assertEquals(1, summary.unsettledSynced());
        assertEquals(0, summary.failed());
        verify(orderClient, times(2)).upsertFinanceSnapshot(any());
    }

    @Test
    void syncShopeeOrderFinanceMapsEscrowAnalyticsToSnapshot() {
        ShopeeFinanceClient shopeeClient = mock(ShopeeFinanceClient.class);
        TiktokFinanceClient tiktokClient = mock(TiktokFinanceClient.class);
        OrderServiceClient orderClient = mock(OrderServiceClient.class);
        when(shopeeClient.getEscrowAnalyticsDetail(11L, "SP-100")).thenReturn(new EscrowAnalyticsDetail(
                "SP-100",
                new BigDecimal("215000"),
                new BigDecimal("265000"),
                new BigDecimal("250000"),
                new BigDecimal("240000"),
                new BigDecimal("10000"),
                new BigDecimal("4800"),
                new BigDecimal("3600"),
                new BigDecimal("6625"),
                BigDecimal.ZERO,
                new BigDecimal("30000"),
                new BigDecimal("25000"),
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                new BigDecimal("-5000"),
                BigDecimal.ZERO,
                BigDecimal.ZERO
        ));

        MarketplaceFinanceSyncService syncService = new MarketplaceFinanceSyncService(shopeeClient, tiktokClient, orderClient);
        MarketplaceConnection conn = new MarketplaceConnection();
        conn.setId(11L);
        conn.setTenantId(5L);

        syncService.syncShopeeOrderFinance(conn, "SP-100", "COMPLETED");

        ArgumentCaptor<OrderFinanceSnapshotRequest> cap = ArgumentCaptor.forClass(OrderFinanceSnapshotRequest.class);
        verify(orderClient).upsertFinanceSnapshot(cap.capture());
        OrderFinanceSnapshotRequest req = cap.getValue();
        assertEquals("SHOPEE", req.getPlatform());
        assertEquals("RELEASED", req.getSettlementStatus());
        assertEquals(new BigDecimal("15025"), req.getPlatformFees());
        assertEquals(new BigDecimal("5000"), req.getSellerShippingCost());
        assertEquals(new BigDecimal("215000"), req.getSellerSettlement());
    }
}
