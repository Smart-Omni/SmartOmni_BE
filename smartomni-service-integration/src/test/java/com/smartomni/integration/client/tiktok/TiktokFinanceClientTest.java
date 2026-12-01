package com.smartomni.integration.client.tiktok;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartomni.integration.client.tiktok.TiktokFinanceClient.OrderStatementTransaction;
import com.smartomni.integration.client.tiktok.TiktokFinanceClient.StatementListResult;
import com.smartomni.integration.client.tiktok.TiktokFinanceClient.StatementTransactionsPage;
import com.smartomni.integration.service.tiktok.TiktokShopApiExecutor;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TiktokFinanceClientTest {

    private final TiktokShopApiExecutor executor = mock(TiktokShopApiExecutor.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final TiktokFinanceClient client = new TiktokFinanceClient(executor, mapper);

    @Test
    void parsesOfficialV202501NestedOrderStatementTransaction() throws Exception {
        when(executor.call(22L, "GET", "/finance/202501/orders/TT-500/statement_transactions", Map.of(), null))
                .thenReturn(mapper.readTree("""
                        {
                          "order_id": "TT-500",
                          "statement_transactions": [{
                            "id": "TXN-TT-500",
                            "type": "ORDER",
                            "order_id": "TT-500",
                            "statement_id": "ST-20261129",
                            "statement_time": 1795824000,
                            "status": "SETTLED",
                            "estimated": false,
                            "currency": "VND",
                            "revenue_amount": "280000",
                            "fee_and_tax_amount": "-36400",
                            "shipping_cost_amount": "-5000",
                            "adjustment_amount": "0",
                            "settlement_amount": "238600",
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

        OrderStatementTransaction txn = client.getOrderStatementTransaction(22L, "TT-500");

        assertEquals("TT-500", txn.orderId());
        assertEquals("TXN-TT-500", txn.transactionId());
        assertEquals("ST-20261129", txn.statementId());
        assertEquals("SETTLED", txn.status());
        assertFalse(txn.estimated());
        assertEquals(new BigDecimal("300000"), txn.grossSalesAmount());
        assertEquals(new BigDecimal("-20000"), txn.sellerDiscountAmount());
        assertEquals(new BigDecimal("-11200"), txn.platformCommissionAmount());
        assertEquals(new BigDecimal("-18000"), txn.transactionFeeAmount());
        assertEquals(new BigDecimal("-3000"), txn.orderProcessingFeeAmount());
        assertEquals(new BigDecimal("-2800"), txn.vatAmount());
        assertEquals(new BigDecimal("-1400"), txn.pitAmount());
        assertEquals(new BigDecimal("-4200"), txn.taxAmount());
        assertEquals(new BigDecimal("20000"), txn.customerShippingFeeAmount());
        assertEquals(new BigDecimal("-25000"), txn.actualShippingFeeAmount());
        assertEquals(new BigDecimal("238600"), txn.settlementAmount());
    }

    @Test
    void parsesV202309StatementsAndV202501StatementTransactions() throws Exception {
        when(executor.call(eq(22L), eq("GET"), eq("/finance/202309/statements"), anyMap(), isNull()))
                .thenReturn(mapper.readTree("""
                        {
                          "next_page_token": "",
                          "total_count": 1,
                          "statements": [{
                            "id": "ST-20261129",
                            "payment_id": "PAY-20261129",
                            "statement_time": 1795824000,
                            "payment_status": "PAID",
                            "currency": "VND",
                            "revenue_amount": "280000",
                            "fee_amount": "-36400",
                            "shipping_cost_amount": "-5000",
                            "adjustment_amount": "0",
                            "settlement_amount": "238600",
                            "order_count": 1
                          }]
                        }
                        """));
        when(executor.call(eq(22L), eq("GET"), eq("/finance/202501/statements/ST-20261129/statement_transactions"), anyMap(), isNull()))
                .thenReturn(mapper.readTree("""
                        {
                          "id": "ST-20261129",
                          "next_page_token": "",
                          "total_count": 1,
                          "statement_transactions": [{
                            "id": "TXN-TT-500",
                            "order_id": "TT-500",
                            "statement_id": "ST-20261129",
                            "status": "SETTLED",
                            "estimated": false,
                            "currency": "VND",
                            "settlement_amount": "238600"
                          }]
                        }
                        """));

        StatementListResult statements = client.getStatements(22L, 1795700000L, 1795900000L, 20, null);
        assertEquals(1, statements.totalCount());
        assertEquals("PAY-20261129", statements.statements().get(0).paymentId());

        StatementTransactionsPage page = client.getStatementTransactions(22L, "ST-20261129", 20, null);
        assertEquals(1, page.totalCount());
        assertEquals("TT-500", page.transactions().get(0).orderId());
    }

    @Test
    void parsesV202507UnsettledEstFields() throws Exception {
        when(executor.call(eq(22L), eq("GET"), eq("/finance/202507/orders/unsettled"), anyMap(), isNull()))
                .thenReturn(mapper.readTree("""
                        {
                          "next_page_token": "",
                          "total_count": 1,
                          "transactions": [{
                            "id": "TXN-TT-700",
                            "order_id": "TT-700",
                            "currency": "VND",
                            "est_revenue_amount": "200000",
                            "est_fee_tax_amount": "-27000",
                            "est_shipping_cost_amount": "0",
                            "est_adjustment_amount": "0",
                            "est_settlement_amount": "173000"
                          }]
                        }
                        """));

        StatementTransactionsPage page = client.getUnsettledTransactionsPage(22L, null, null, 20, null);
        assertEquals(1, page.totalCount());
        OrderStatementTransaction txn = page.transactions().get(0);
        assertEquals("UNSETTLED", txn.status());
        assertTrue(txn.estimated());
        assertEquals(new BigDecimal("173000"), txn.settlementAmount());
        assertEquals(new BigDecimal("-27000"), txn.feeAndTaxAmount());
    }
}
