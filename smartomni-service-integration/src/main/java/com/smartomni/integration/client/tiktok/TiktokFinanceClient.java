package com.smartomni.integration.client.tiktok;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartomni.common.exception.BusinessException;
import com.smartomni.integration.service.tiktok.TiktokShopApiExecutor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Money of a TikTok order, built from order data because neither the simulator nor its contracts expose a finance
 * API (no {@code /finance/202309/statements}, no {@code statement_transactions}). The escrow view is read from
 * {@code GET /order/202407/orders/{order_id}/price_detail} (scope {@code sim.order.read}); settlements are estimated
 * by {@code TiktokFinanceEstimateService} from COMPLETED orders.
 */
@Slf4j
@Component
public class TiktokFinanceClient {

    public static final String SOURCE_PRICE_DETAIL = "ORDER_PRICE_DETAIL";
    public static final String SOURCE_ESTIMATED = "ESTIMATED_FROM_ORDERS";
    public static final String SOURCE_STATEMENT_TRANSACTIONS = "STATEMENT_TRANSACTIONS";
    static final String PRICE_DETAIL_PATH = "/order/202407/orders/%s/price_detail";
    static final String ORDER_STATEMENT_TRANSACTIONS_PATH = "/finance/202501/orders/%s/statement_transactions";
    static final String STATEMENT_TRANSACTIONS_PATH = "/finance/202501/statements/%s/statement_transactions";
    static final String STATEMENTS_PATH = "/finance/202309/statements";
    static final String UNSETTLED_PATH = "/finance/202507/orders/unsettled";

    private final TiktokShopApiExecutor executor;
    private final ObjectMapper mapper;

    public TiktokFinanceClient(TiktokShopApiExecutor executor, ObjectMapper mapper) {
        this.executor = executor;
        this.mapper = mapper;
    }

    /** Price breakdown of the whole order or of one line item (amounts are VND). */
    public record PriceBreakdown(
            String id,
            BigDecimal skuListPrice,
            BigDecimal skuSalePrice,
            BigDecimal subtotalDeductionSeller,
            BigDecimal subtotalDeductionPlatform,
            BigDecimal subtotal,
            BigDecimal shippingListPrice,
            BigDecimal shippingFeeDeductionSeller,
            BigDecimal shippingFeeDeductionPlatform,
            BigDecimal shippingSalePrice,
            BigDecimal taxAmount,
            BigDecimal payment,
            BigDecimal total
    ) {}

    /**
     * Escrow view of an order. Fields that only a finance statement could provide (escrow/settlement amount,
     * commission, service and transaction fees, refunds) are {@code null}: unknown, not zero.
     * {@code buyerTotalAmount} is {@code payment} (what the buyer pays), {@code orderOriginalPrice} is
     * {@code sku_list_price}, {@code shippingFee} is {@code shipping_sale_price}.
     */
    public record TiktokEscrowDetail(
            String orderId,
            BigDecimal escrowAmount,
            BigDecimal buyerTotalAmount,
            BigDecimal orderOriginalPrice,
            BigDecimal platformDiscount,
            BigDecimal sellerDiscount,
            BigDecimal commissionFee,
            BigDecimal serviceFee,
            BigDecimal transactionFee,
            BigDecimal shippingFee,
            BigDecimal refundAmount,
            String currency,
            String paymentMethod,
            PriceBreakdown order,
            List<PriceBreakdown> lineItems,
            String source
    ) {}

    public record TiktokSettlementSummary(
            String statementId,
            Long statementTime,
            BigDecimal settlementAmount,
            String currency,
            String status,
            Long paidTime
    ) {}

    /** Sums of the {@code payment} block of the orders counted in an estimate. */
    public record SettlementTotals(
            int orderCount,
            BigDecimal subTotal,
            BigDecimal sellerDiscount,
            BigDecimal platformDiscount,
            BigDecimal shippingFee,
            BigDecimal tax,
            BigDecimal totalAmount,
            String currency
    ) {}

    /**
     * Settlements result. With {@code estimated=true} and {@code source=ESTIMATED_FROM_ORDERS} each row is one
     * COMPLETED order ({@code statementId} = order id, {@code settlementAmount} = {@code payment.total_amount}) and
     * {@code totals} holds the sums: this is NOT a platform statement.
     */
    public record TiktokSettlementListResult(
            List<TiktokSettlementSummary> settlements,
            String nextPageToken,
            int total,
            boolean estimated,
            String source,
            SettlementTotals totals
    ) {
        public TiktokSettlementListResult(List<TiktokSettlementSummary> settlements, String nextPageToken, int total) {
            this(settlements, nextPageToken, total, false, null, null);
        }
    }

    /**
     * Escrow view of one order from Get Price Detail ({@code GET /order/202407/orders/{order_id}/price_detail}).
     *
     * @throws BusinessException 400 {@code TIKTOK_ORDER_ID_INVALID} for a malformed id
     * @throws TiktokApiException when TikTok fails; an unknown order is TikTok's 404
     */
    public TiktokEscrowDetail getEscrowDetail(Long connectionId, String orderId) {
        if (orderId == null || !orderId.trim().matches("[A-Za-z0-9_-]{1,64}")) {
            throw new BusinessException("Invalid TikTok order id", HttpStatus.BAD_REQUEST, "TIKTOK_ORDER_ID_INVALID");
        }
        String id = orderId.trim();
        JsonNode data = executor.call(connectionId, "GET", String.format(PRICE_DETAIL_PATH, id), Map.of(), null);

        PriceBreakdown order = breakdown(id, data);
        List<PriceBreakdown> lines = new ArrayList<>();
        for (JsonNode line : data.path("line_items")) {
            lines.add(breakdown(line.path("id").asText(null), line));
        }
        return new TiktokEscrowDetail(
                id,
                null,
                order.payment(),
                order.skuListPrice(),
                order.subtotalDeductionPlatform(),
                order.subtotalDeductionSeller(),
                null,
                null,
                null,
                order.shippingSalePrice(),
                null,
                data.path("currency").asText("VND"),
                null,
                order,
                lines,
                SOURCE_PRICE_DETAIL);
    }

    public record OrderStatementTransaction(
            String orderId,
            String transactionId,
            String statementId,
            Long statementTime,
            String status,
            boolean estimated,
            String currency,
            BigDecimal revenueAmount,
            BigDecimal feeAndTaxAmount,
            BigDecimal shippingCostAmount,
            BigDecimal adjustmentAmount,
            BigDecimal settlementAmount,
            BigDecimal grossSalesAmount,
            BigDecimal sellerDiscountAmount,
            BigDecimal platformDiscountAmount,
            BigDecimal customerRefundAmount,
            BigDecimal platformCommissionAmount,
            BigDecimal serviceFeeAmount,
            BigDecimal transactionFeeAmount,
            BigDecimal orderProcessingFeeAmount,
            BigDecimal vatAmount,
            BigDecimal pitAmount,
            BigDecimal taxAmount,
            BigDecimal customerShippingFeeAmount,
            BigDecimal actualShippingFeeAmount,
            BigDecimal shippingFeeSubsidyAmount,
            BigDecimal sellerShippingDiscountAmount,
            BigDecimal returnShippingFeeAmount
    ) {}

    public record StatementSummary(
            String id,
            String paymentId,
            Long statementTime,
            String paymentStatus,
            String currency,
            BigDecimal revenueAmount,
            BigDecimal feeAmount,
            BigDecimal shippingCostAmount,
            BigDecimal adjustmentAmount,
            BigDecimal settlementAmount,
            int orderCount
    ) {}

    public record StatementListResult(
            List<StatementSummary> statements,
            String nextPageToken,
            int totalCount
    ) {}

    public record StatementTransactionsPage(
            List<OrderStatementTransaction> transactions,
            String nextPageToken,
            int totalCount
    ) {}

    /** Reads per-order statement transaction breakdown (GET /finance/202501/orders/{order_id}/statement_transactions). */
    public OrderStatementTransaction getOrderStatementTransaction(Long connectionId, String orderId) {
        if (orderId == null || !orderId.trim().matches("[A-Za-z0-9_-]{1,64}")) {
            throw new BusinessException("Invalid TikTok order id", HttpStatus.BAD_REQUEST, "TIKTOK_ORDER_ID_INVALID");
        }
        String id = orderId.trim();
        JsonNode data = executor.call(connectionId, "GET", String.format(ORDER_STATEMENT_TRANSACTIONS_PATH, id), Map.of(), null);
        JsonNode txns = data.path("statement_transactions");
        JsonNode txn = txns.isArray() && !txns.isEmpty() ? txns.get(0) : data;
        return parseStatementTransaction(id, txn);
    }

    /** Reads transactions belonging to one statement (GET /finance/202501/statements/{statement_id}/statement_transactions). */
    public StatementTransactionsPage getStatementTransactions(Long connectionId, String statementId,
                                                              int pageSize, String pageToken) {
        if (statementId == null || !statementId.trim().matches("[A-Za-z0-9_-]{1,64}")) {
            throw new BusinessException("Invalid TikTok statement id", HttpStatus.BAD_REQUEST, "TIKTOK_STATEMENT_ID_INVALID");
        }
        Map<String, String> query = new java.util.LinkedHashMap<>();
        query.put("page_size", String.valueOf(Math.max(1, Math.min(pageSize, 100))));
        if (pageToken != null && !pageToken.isBlank()) query.put("page_token", pageToken.trim());

        JsonNode data = executor.call(connectionId, "GET",
                String.format(STATEMENT_TRANSACTIONS_PATH, statementId.trim()), query, null);
        JsonNode rows = data.path("statement_transactions");
        if (!rows.isArray()) {
            rows = data.path("transactions");
        }
        List<OrderStatementTransaction> list = new ArrayList<>();
        if (rows.isArray()) {
            for (JsonNode txn : rows) {
                list.add(parseStatementTransaction(txn.path("order_id").asText(null), txn));
            }
        }
        return new StatementTransactionsPage(
                list,
                data.path("next_page_token").asText(""),
                data.path("total_count").asInt(list.size()));
    }

    /** Reads daily settlement statements (GET /finance/202309/statements). */
    public StatementListResult getStatements(Long connectionId, Long statementTimeGe, Long statementTimeLt,
                                             int pageSize, String pageToken) {
        Map<String, String> query = new java.util.LinkedHashMap<>();
        query.put("page_size", String.valueOf(Math.max(1, Math.min(pageSize, 100))));
        if (statementTimeGe != null) query.put("statement_time_ge", String.valueOf(statementTimeGe));
        if (statementTimeLt != null) query.put("statement_time_lt", String.valueOf(statementTimeLt));
        if (pageToken != null && !pageToken.isBlank()) query.put("page_token", pageToken.trim());

        JsonNode data = executor.call(connectionId, "GET", STATEMENTS_PATH, query, null);
        List<StatementSummary> list = new ArrayList<>();
        for (JsonNode st : data.path("statements")) {
            list.add(new StatementSummary(
                    st.path("id").asText(null),
                    st.path("payment_id").asText(null),
                    st.hasNonNull("statement_time") ? st.path("statement_time").asLong() : null,
                    st.path("payment_status").asText(null),
                    st.path("currency").asText("VND"),
                    amount(st, "revenue_amount"),
                    amount(st, "fee_amount"),
                    amount(st, "shipping_cost_amount"),
                    amount(st, "adjustment_amount"),
                    amount(st, "settlement_amount"),
                    st.path("order_count").asInt(0)
            ));
        }
        return new StatementListResult(list, data.path("next_page_token").asText(""), data.path("total_count").asInt(list.size()));
    }

    /** Reads unsettled paid orders (GET /finance/202507/orders/unsettled). */
    public List<OrderStatementTransaction> getUnsettledTransactions(Long connectionId, int pageSize, String pageToken) {
        return getUnsettledTransactionsPage(connectionId, null, null, pageSize, pageToken).transactions();
    }

    /** Reads one page of unsettled paid orders with optional search_time_ge/lt filters (GET /finance/202507/orders/unsettled). */
    public StatementTransactionsPage getUnsettledTransactionsPage(Long connectionId, Long searchTimeGe, Long searchTimeLt,
                                                                  int pageSize, String pageToken) {
        Map<String, String> query = new java.util.LinkedHashMap<>();
        query.put("page_size", String.valueOf(Math.max(1, Math.min(pageSize, 100))));
        query.put("sort_field", "order_create_time");
        if (searchTimeGe != null) query.put("search_time_ge", String.valueOf(searchTimeGe));
        if (searchTimeLt != null) query.put("search_time_lt", String.valueOf(searchTimeLt));
        if (pageToken != null && !pageToken.isBlank()) query.put("page_token", pageToken.trim());

        JsonNode data = executor.call(connectionId, "GET", UNSETTLED_PATH, query, null);
        List<OrderStatementTransaction> list = new ArrayList<>();
        for (JsonNode txn : data.path("transactions")) {
            list.add(parseStatementTransaction(txn.path("order_id").asText(null), txn));
        }
        return new StatementTransactionsPage(
                list,
                data.path("next_page_token").asText(""),
                data.path("total_count").asInt(list.size()));
    }

    private static OrderStatementTransaction parseStatementTransaction(String fallbackOrderId, JsonNode txn) {
        JsonNode rev = txn.path("revenue_breakdown");
        JsonNode feeTax = txn.path("fee_tax_breakdown");
        JsonNode feeNode = feeTax.has("fee") && feeTax.path("fee").isObject() ? feeTax.path("fee") : feeTax;
        JsonNode taxNode = feeTax.has("tax") && feeTax.path("tax").isObject() ? feeTax.path("tax") : feeTax;
        JsonNode ship = txn.path("shipping_cost_breakdown");

        BigDecimal vat = amount(taxNode, "vat_amount");
        BigDecimal pit = amount(taxNode, "pit_amount");
        BigDecimal explicitTax = amount(taxNode, "tax_amount");
        BigDecimal totalTax = explicitTax;
        if (totalTax == null && (vat != null || pit != null)) {
            totalTax = (vat != null ? vat : BigDecimal.ZERO).add(pit != null ? pit : BigDecimal.ZERO);
        }

        String txnId = firstText(txn, "id", "transaction_id");
        boolean isUnsettledShape = txn.hasNonNull("est_settlement_amount")
                || "UNSETTLED".equalsIgnoreCase(txn.path("status").asText(""));

        return new OrderStatementTransaction(
                txn.path("order_id").asText(fallbackOrderId),
                txnId,
                txn.path("statement_id").asText(null),
                txn.hasNonNull("statement_time") ? txn.path("statement_time").asLong() : null,
                txn.path("status").asText(isUnsettledShape ? "UNSETTLED" : null),
                txn.has("estimated") ? txn.path("estimated").asBoolean(false) : isUnsettledShape,
                txn.path("currency").asText("VND"),
                firstAmount(txn, "revenue_amount", "est_revenue_amount"),
                firstAmount(txn, "fee_and_tax_amount", "est_fee_tax_amount"),
                firstAmount(txn, "shipping_cost_amount", "est_shipping_cost_amount"),
                firstAmount(txn, "adjustment_amount", "est_adjustment_amount"),
                firstAmount(txn, "settlement_amount", "est_settlement_amount"),
                firstAmount(rev, "subtotal_before_discount_amount", "gross_sales_amount"),
                amount(rev, "seller_discount_amount"),
                amount(rev, "platform_discount_amount"),
                firstAmount(rev, "refund_subtotal_before_discount_amount", "customer_refund_amount"),
                amount(feeNode, "platform_commission_amount"),
                firstAmount(feeNode, "sfp_service_fee_amount", "service_fee_amount"),
                amount(feeNode, "transaction_fee_amount"),
                amount(feeNode, "order_processing_fee_amount"),
                vat,
                pit,
                totalTax,
                firstAmount(ship, "customer_paid_shipping_fee_amount", "customer_shipping_fee_amount"),
                amount(ship, "actual_shipping_fee_amount"),
                amount(ship, "shipping_fee_subsidy_amount"),
                amount(ship, "seller_shipping_discount_amount"),
                amount(ship, "return_shipping_fee_amount")
        );
    }

    private static String firstText(JsonNode node, String... fields) {
        for (String f : fields) {
            if (node.hasNonNull(f)) {
                String v = node.path(f).asText("");
                if (!v.isBlank()) return v;
            }
        }
        return null;
    }

    private static BigDecimal firstAmount(JsonNode node, String... fields) {
        for (String f : fields) {
            BigDecimal v = amount(node, f);
            if (v != null) return v;
        }
        return null;
    }

    private static PriceBreakdown breakdown(String id, JsonNode node) {
        return new PriceBreakdown(id,
                amount(node, "sku_list_price"),
                amount(node, "sku_sale_price"),
                amount(node, "subtotal_deduction_seller"),
                amount(node, "subtotal_deduction_platform"),
                amount(node, "subtotal"),
                amount(node, "shipping_list_price"),
                amount(node, "shipping_fee_deduction_seller"),
                amount(node, "shipping_fee_deduction_platform"),
                amount(node, "shipping_sale_price"),
                amount(node, "tax_amount"),
                amount(node, "payment"),
                amount(node, "total"));
    }

    /** TikTok amounts are strings; null when absent or not numeric. */
    static BigDecimal amount(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (value.isMissingNode() || value.isNull()) {
            return null;
        }
        try {
            return new BigDecimal(value.asText().trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
