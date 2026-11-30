package com.smartomni.integration.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartomni.common.dto.ApiResponse;
import com.smartomni.common.exception.GlobalExceptionHandler;
import com.smartomni.integration.client.tiktok.TiktokApiException;
import com.smartomni.integration.client.tiktok.TiktokFinanceClient;
import com.smartomni.integration.client.tiktok.TiktokFinanceClient.OrderStatementTransaction;
import com.smartomni.integration.client.tiktok.TiktokFinanceClient.SettlementTotals;
import com.smartomni.integration.client.tiktok.TiktokFinanceClient.StatementListResult;
import com.smartomni.integration.client.tiktok.TiktokFinanceClient.StatementSummary;
import com.smartomni.integration.client.tiktok.TiktokFinanceClient.TiktokEscrowDetail;
import com.smartomni.integration.client.tiktok.TiktokFinanceClient.TiktokSettlementListResult;
import com.smartomni.integration.client.tiktok.TiktokFinanceClient.TiktokSettlementSummary;
import com.smartomni.integration.entity.MarketplaceConnection;
import com.smartomni.integration.exception.TiktokApiExceptionHandler;
import com.smartomni.integration.service.catalog.TiktokTenantConnections;
import com.smartomni.integration.service.finance.MarketplaceFinanceSyncService;
import com.smartomni.integration.service.finance.MarketplaceFinanceSyncService.TiktokFinanceSyncSummary;
import com.smartomni.integration.service.tiktok.TiktokFinanceEstimateService;
import com.smartomni.integration.service.tiktok.TiktokShopApiExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@DisplayName("TiktokFinanceController Unit Tests")
class TiktokFinanceControllerTest {

    private TiktokTenantConnections tenantConnections;
    private TiktokFinanceClient financeClient;
    private TiktokFinanceEstimateService estimateService;
    private TiktokFinanceController controller;

    @BeforeEach
    void setUp() {
        tenantConnections = mock(TiktokTenantConnections.class);
        financeClient = mock(TiktokFinanceClient.class);
        estimateService = mock(TiktokFinanceEstimateService.class);
        controller = new TiktokFinanceController(tenantConnections, financeClient, estimateService);

        MarketplaceConnection connection = new MarketplaceConnection();
        connection.setId(77L);
        connection.setTenantId(1L);
        connection.setPlatform(MarketplaceConnection.Platform.TIKTOK_SHOP);
        connection.setStatus(MarketplaceConnection.ConnectionStatus.CONNECTED);
        when(tenantConnections.requireConnected()).thenReturn(connection);
    }

    @Test
    @DisplayName("settlements fall back to order estimate when live statement API returns 403/404")
    void getSettlements_IsAnEstimate() {
        when(financeClient.getStatements(77L, 1700000000L, 1700086400L, 20, null))
                .thenThrow(new TiktokApiException("missing_scope", 403, -1, "req-1", false));
        TiktokSettlementListResult result = new TiktokSettlementListResult(
                List.of(new TiktokSettlementSummary("ORD-1", 1800000000L, new BigDecimal("250000"), "VND", "ESTIMATED", null)),
                null, 1, true, TiktokFinanceClient.SOURCE_ESTIMATED,
                new SettlementTotals(1, new BigDecimal("230000"), BigDecimal.ZERO, BigDecimal.ZERO,
                        new BigDecimal("20000"), BigDecimal.ZERO, new BigDecimal("250000"), "VND"));
        when(estimateService.estimate(77L, 1700000000L, 1700086400L)).thenReturn(result);

        ResponseEntity<ApiResponse<TiktokSettlementListResult>> res =
                controller.getSettlements(1700000000L, 1700086400L, 20, null);

        assertEquals(HttpStatus.OK, res.getStatusCode());
        TiktokSettlementListResult data = res.getBody().getData();
        assertTrue(data.estimated());
        assertEquals("ESTIMATED_FROM_ORDERS", data.source());
        assertEquals(new BigDecimal("250000"), data.totals().totalAmount());
    }

    @Test
    @DisplayName("settlements return live TikTok statements when Finance API is available")
    void getSettlements_UsesLiveStatements() {
        when(financeClient.getStatements(77L, 1700000000L, 1700086400L, 20, null))
                .thenReturn(new StatementListResult(
                        List.of(new StatementSummary("ST-20261129", "PAY-20261129", 1795824000L, "PAID", "VND",
                                new BigDecimal("280000"), new BigDecimal("-36400"), new BigDecimal("-5000"),
                                BigDecimal.ZERO, new BigDecimal("238600"), 1)),
                        "", 1));

        TiktokSettlementListResult data = controller.getSettlements(1700000000L, 1700086400L, 20, null).getBody().getData();

        assertFalse(data.estimated());
        assertEquals(TiktokFinanceClient.SOURCE_STATEMENT_TRANSACTIONS, data.source());
        assertEquals(1, data.settlements().size());
        assertEquals("ST-20261129", data.settlements().get(0).statementId());
        assertEquals(new BigDecimal("238600"), data.settlements().get(0).settlementAmount());
        verifyNoInteractions(estimateService);
    }

    @Test
    @DisplayName("escrow falls back to price_detail when statement_transactions returns 404")
    void getEscrowDetail_FromPriceDetail() throws Exception {
        TiktokShopApiExecutor executor = mock(TiktokShopApiExecutor.class);
        ObjectMapper mapper = new ObjectMapper();
        when(executor.call(77L, "GET", "/order/202407/orders/ORD-1/price_detail", Map.of(), null))
                .thenReturn(mapper.readTree(TiktokFinanceClientFixtures.PRICE_DETAIL));
        when(executor.call(77L, "GET", "/finance/202501/orders/ORD-1/statement_transactions", Map.of(), null))
                .thenThrow(new TiktokApiException("not found", 404, -1, "req-2", false));
        controller = new TiktokFinanceController(tenantConnections, new TiktokFinanceClient(executor, mapper), estimateService);

        TiktokEscrowDetail data = controller.getEscrowDetail("ORD-1").getBody().getData();

        assertEquals("ORDER_PRICE_DETAIL", data.source());
        assertEquals(new BigDecimal("265000"), data.buyerTotalAmount());
        assertNull(data.escrowAmount());
        assertNull(data.commissionFee());
        assertEquals(2, data.lineItems().size());
    }

    @Test
    @DisplayName("escrow enriches price_detail with live statement_transactions fees and settlement")
    void getEscrowDetail_EnrichedWithLiveStatementTransactions() throws Exception {
        TiktokShopApiExecutor executor = mock(TiktokShopApiExecutor.class);
        ObjectMapper mapper = new ObjectMapper();
        when(executor.call(77L, "GET", "/order/202407/orders/ORD-1/price_detail", Map.of(), null))
                .thenReturn(mapper.readTree(TiktokFinanceClientFixtures.PRICE_DETAIL));
        when(executor.call(77L, "GET", "/finance/202501/orders/ORD-1/statement_transactions", Map.of(), null))
                .thenReturn(mapper.readTree("""
                        {
                          "order_id": "ORD-1",
                          "statement_transactions": [{
                            "id": "TXN-ORD-1",
                            "order_id": "ORD-1",
                            "currency": "VND",
                            "settlement_amount": "210000",
                            "fee_tax_breakdown": {
                              "fee": {
                                "platform_commission_amount": "-10000",
                                "transaction_fee_amount": "-15000",
                                "order_processing_fee_amount": "-3000"
                              }
                            },
                            "revenue_breakdown": {
                              "refund_subtotal_before_discount_amount": "0"
                            }
                          }]
                        }
                        """));
        controller = new TiktokFinanceController(tenantConnections, new TiktokFinanceClient(executor, mapper), estimateService);

        TiktokEscrowDetail data = controller.getEscrowDetail("ORD-1").getBody().getData();

        assertEquals(TiktokFinanceClient.SOURCE_STATEMENT_TRANSACTIONS, data.source());
        assertEquals(new BigDecimal("210000"), data.escrowAmount());
        assertEquals(new BigDecimal("10000"), data.commissionFee());
        assertEquals(new BigDecimal("15000"), data.transactionFee());
        assertEquals(new BigDecimal("3000"), data.serviceFee());
        assertEquals(2, data.lineItems().size());
    }

    @Test
    @DisplayName("POST /sync triggers TikTok finance backfill and returns counts")
    void syncFinanceSnapshots_DelegatesToBackfillService() {
        MarketplaceFinanceSyncService syncService = mock(MarketplaceFinanceSyncService.class);
        when(syncService.syncTiktokStatementsAndUnsettled(any(), eq(100L), eq(200L)))
                .thenReturn(new TiktokFinanceSyncSummary(3, 2, 0));
        controller = new TiktokFinanceController(tenantConnections, financeClient, estimateService, syncService);

        var res = controller.syncFinanceSnapshots(100L, 200L);
        assertEquals(HttpStatus.OK, res.getStatusCode());
        assertEquals(3, res.getBody().getData().settledSynced());
        assertEquals(2, res.getBody().getData().unsettledSynced());
    }

    @Test
    @DisplayName("unknown order answers an explicit error, not 500")
    void getEscrowDetail_UnknownOrderIsExplicit() throws Exception {
        when(financeClient.getEscrowDetail(77L, "NOPE"))
                .thenThrow(new TiktokApiException("TikTok rejected the request: HTTP 404 order does not exist", 404, null, null, false));
        var mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new TiktokApiExceptionHandler(), new GlobalExceptionHandler()).build();

        mvc.perform(get("/api/v1/tiktok/finance/escrow/NOPE"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("TIKTOK_NOT_FOUND"));
    }
}
