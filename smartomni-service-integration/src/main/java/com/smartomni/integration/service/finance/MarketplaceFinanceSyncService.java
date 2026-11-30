package com.smartomni.integration.service.finance;

import com.smartomni.common.dto.OrderFinanceSnapshotRequest;
import com.smartomni.integration.client.order.OrderServiceClient;
import com.smartomni.integration.client.shopee.ShopeeFinanceClient;
import com.smartomni.integration.client.shopee.ShopeeFinanceClient.EscrowAnalyticsDetail;
import com.smartomni.integration.client.tiktok.TiktokFinanceClient;
import com.smartomni.integration.client.tiktok.TiktokFinanceClient.OrderStatementTransaction;
import com.smartomni.integration.client.tiktok.TiktokFinanceClient.StatementListResult;
import com.smartomni.integration.client.tiktok.TiktokFinanceClient.StatementSummary;
import com.smartomni.integration.client.tiktok.TiktokFinanceClient.StatementTransactionsPage;
import com.smartomni.integration.entity.MarketplaceConnection;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;

/**
 * Fetches normalized marketplace finance data (Shopee escrow detail & TikTok statement_transactions)
 * and persists per-order snapshots in order-service.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MarketplaceFinanceSyncService {

    private final ShopeeFinanceClient shopeeFinanceClient;
    private final TiktokFinanceClient tiktokFinanceClient;
    private final OrderServiceClient orderServiceClient;

    public void syncShopeeOrderFinance(MarketplaceConnection connection, String orderSn, String orderStatus) {
        if (connection == null || orderSn == null || orderSn.isBlank()) {
            return;
        }
        try {
            EscrowAnalyticsDetail d = shopeeFinanceClient.getEscrowAnalyticsDetail(connection.getId(), orderSn);
            BigDecimal commission = nz(d.commissionFee());
            BigDecimal service = nz(d.serviceFee());
            BigDecimal transaction = nz(d.sellerTransactionFee());
            BigDecimal tax = nz(d.escrowTax());
            BigDecimal platformFees = commission.add(service).add(transaction);

            BigDecimal actualShip = nz(d.actualShippingFee());
            BigDecimal buyerShip = nz(d.buyerPaidShippingFee());
            BigDecimal rebate = nz(d.shopeeShippingRebate());
            BigDecimal sellerShipDisc = nz(d.sellerShippingDiscount());
            BigDecimal sellerShippingCost = actualShip.subtract(buyerShip).subtract(rebate).subtract(sellerShipDisc).max(BigDecimal.ZERO);

            BigDecimal sellerReturnRefund = d.sellerReturnRefund() != null ? d.sellerReturnRefund().abs() : BigDecimal.ZERO;
            BigDecimal reverseShipping = nz(d.reverseShippingFee());
            BigDecimal merch = d.orderDiscountedPrice() != null ? d.orderDiscountedPrice()
                    : (d.orderOriginalPrice() != null ? d.orderOriginalPrice().subtract(nz(d.voucherFromSeller())).max(BigDecimal.ZERO) : null);

            boolean released = "COMPLETED".equalsIgnoreCase(orderStatus);
            OrderFinanceSnapshotRequest req = OrderFinanceSnapshotRequest.builder()
                    .tenantId(connection.getTenantId())
                    .connectionId(connection.getId())
                    .platform("SHOPEE")
                    .platformOrderId(orderSn)
                    .currency("VND")
                    .settlementStatus(released ? "RELEASED" : "PENDING")
                    .estimated(!released)
                    .buyerPayment(d.buyerTotalAmount())
                    .merchandiseValue(merch)
                    .commissionFee(d.commissionFee())
                    .serviceFee(d.serviceFee())
                    .transactionFee(d.sellerTransactionFee())
                    .taxAmount(d.escrowTax())
                    .platformFees(platformFees)
                    .actualShippingFee(d.actualShippingFee())
                    .buyerPaidShippingFee(d.buyerPaidShippingFee())
                    .platformShippingRebate(d.shopeeShippingRebate())
                    .sellerShippingDiscount(d.sellerShippingDiscount())
                    .sellerShippingCost(sellerShippingCost)
                    .sellerReturnRefund(sellerReturnRefund)
                    .reverseShippingFee(reverseShipping)
                    .otherAdjustments(BigDecimal.ZERO)
                    .sellerSettlement(d.escrowAmount())
                    .sourceEndpoint("GET /api/v2/payment/get_escrow_detail")
                    .sourceWatermark(Instant.now())
                    .build();
            orderServiceClient.upsertFinanceSnapshot(req);
        } catch (Exception ex) {
            log.warn("Best-effort Shopee finance snapshot sync skipped for order {}: {}", orderSn, ex.getMessage());
        }
    }

    public record TiktokFinanceSyncSummary(int settledSynced, int unsettledSynced, int failed) {}

    public void syncTiktokOrderFinance(MarketplaceConnection connection, String orderId) {
        if (connection == null || orderId == null || orderId.isBlank()) {
            return;
        }
        try {
            OrderStatementTransaction txn = tiktokFinanceClient.getOrderStatementTransaction(connection.getId(), orderId);
            upsertTiktokTransactionSnapshot(connection, txn, "GET /finance/202501/orders/{order_id}/statement_transactions");
        } catch (Exception ex) {
            log.warn("Best-effort TikTok finance snapshot sync skipped for order {}: {}", orderId, ex.getMessage());
        }
    }

    /**
     * Backfills TikTok finance snapshots for settled statements (202309 + 202501) and unsettled orders (202507).
     */
    public TiktokFinanceSyncSummary syncTiktokStatementsAndUnsettled(MarketplaceConnection connection,
                                                                     Long fromEpoch, Long toEpoch) {
        if (connection == null || connection.getId() == null) {
            return new TiktokFinanceSyncSummary(0, 0, 0);
        }
        int settledSynced = 0;
        int unsettledSynced = 0;
        int failed = 0;

        Set<String> seenStatementTokens = new HashSet<>();
        String stToken = null;
        for (int page = 0; page < 50; page++) {
            StatementListResult stList = tiktokFinanceClient.getStatements(connection.getId(), fromEpoch, toEpoch, 100, stToken);
            if (stList == null || stList.statements() == null || stList.statements().isEmpty()) {
                break;
            }
            for (StatementSummary st : stList.statements()) {
                if (st.id() == null || st.id().isBlank()) continue;
                Set<String> seenTxnTokens = new HashSet<>();
                String txnToken = null;
                for (int tp = 0; tp < 50; tp++) {
                    StatementTransactionsPage txnPage = tiktokFinanceClient.getStatementTransactions(
                            connection.getId(), st.id(), 100, txnToken);
                    if (txnPage == null || txnPage.transactions() == null || txnPage.transactions().isEmpty()) {
                        break;
                    }
                    for (OrderStatementTransaction txn : txnPage.transactions()) {
                        try {
                            upsertTiktokTransactionSnapshot(connection, txn,
                                    "GET /finance/202501/statements/{statement_id}/statement_transactions");
                            settledSynced++;
                        } catch (Exception ex) {
                            failed++;
                            log.warn("Failed to upsert settled TikTok finance snapshot for order {}: {}",
                                    txn.orderId(), ex.getMessage());
                        }
                    }
                    txnToken = blankToNull(txnPage.nextPageToken());
                    if (txnToken == null || !seenTxnTokens.add(txnToken)) break;
                }
            }
            stToken = blankToNull(stList.nextPageToken());
            if (stToken == null || !seenStatementTokens.add(stToken)) break;
        }

        Set<String> seenUnsettledTokens = new HashSet<>();
        String unsettledToken = null;
        for (int page = 0; page < 50; page++) {
            StatementTransactionsPage unsettledPage = tiktokFinanceClient.getUnsettledTransactionsPage(
                    connection.getId(), fromEpoch, toEpoch, 100, unsettledToken);
            if (unsettledPage == null || unsettledPage.transactions() == null || unsettledPage.transactions().isEmpty()) {
                break;
            }
            for (OrderStatementTransaction txn : unsettledPage.transactions()) {
                try {
                    upsertTiktokTransactionSnapshot(connection, txn, "GET /finance/202507/orders/unsettled");
                    unsettledSynced++;
                } catch (Exception ex) {
                    failed++;
                    log.warn("Failed to upsert unsettled TikTok finance snapshot for order {}: {}",
                            txn.orderId(), ex.getMessage());
                }
            }
            unsettledToken = blankToNull(unsettledPage.nextPageToken());
            if (unsettledToken == null || !seenUnsettledTokens.add(unsettledToken)) break;
        }

        return new TiktokFinanceSyncSummary(settledSynced, unsettledSynced, failed);
    }

    private void upsertTiktokTransactionSnapshot(MarketplaceConnection connection, OrderStatementTransaction txn,
                                                 String sourceEndpoint) {
        if (txn == null || txn.orderId() == null || txn.orderId().isBlank()) {
            return;
        }
        BigDecimal commission = absNz(txn.platformCommissionAmount());
        BigDecimal service = absNz(txn.serviceFeeAmount()).add(absNz(txn.orderProcessingFeeAmount()));
        BigDecimal transaction = absNz(txn.transactionFeeAmount());
        BigDecimal tax = absNz(txn.taxAmount());
        // Only negative adjustments are seller deductions; positive adjustments are seller credits.
        BigDecimal adjCharge = (txn.adjustmentAmount() != null && txn.adjustmentAmount().signum() < 0)
                ? txn.adjustmentAmount().abs()
                : BigDecimal.ZERO;
        BigDecimal platformFees = commission.add(service).add(transaction);

        BigDecimal actualShip = absNz(txn.actualShippingFeeAmount());
        BigDecimal customerShip = nz(txn.customerShippingFeeAmount());
        BigDecimal subsidy = nz(txn.shippingFeeSubsidyAmount());
        BigDecimal sellerShippingCost = actualShip.subtract(customerShip).subtract(subsidy).max(BigDecimal.ZERO);

        BigDecimal sellerReturnRefund = absNz(txn.customerRefundAmount());
        BigDecimal reverseShipping = absNz(txn.returnShippingFeeAmount());
        BigDecimal gross = nz(txn.grossSalesAmount());
        BigDecimal sellerDisc = absNz(txn.sellerDiscountAmount());
        BigDecimal platformDisc = absNz(txn.platformDiscountAmount());
        BigDecimal merch = gross.subtract(sellerDisc).max(BigDecimal.ZERO);
        BigDecimal buyerPayment = gross.subtract(sellerDisc).subtract(platformDisc).add(customerShip).max(BigDecimal.ZERO);

        OrderFinanceSnapshotRequest req = OrderFinanceSnapshotRequest.builder()
                .tenantId(connection.getTenantId())
                .connectionId(connection.getId())
                .platform("TIKTOK_SHOP")
                .platformOrderId(txn.orderId())
                .currency(txn.currency() != null ? txn.currency() : "VND")
                .settlementStatus(txn.status() != null ? txn.status() : "UNSETTLED")
                .estimated(txn.estimated())
                .statementId(txn.statementId())
                .statementTime(txn.statementTime() != null ? Instant.ofEpochSecond(txn.statementTime()) : null)
                .buyerPayment(buyerPayment)
                .merchandiseValue(merch)
                .commissionFee(commission)
                .serviceFee(service)
                .transactionFee(transaction)
                .taxAmount(tax)
                .platformFees(platformFees)
                .actualShippingFee(actualShip)
                .buyerPaidShippingFee(customerShip)
                .platformShippingRebate(subsidy)
                .sellerShippingDiscount(absNz(txn.sellerShippingDiscountAmount()))
                .sellerShippingCost(sellerShippingCost)
                .sellerReturnRefund(sellerReturnRefund)
                .reverseShippingFee(reverseShipping)
                .otherAdjustments(adjCharge)
                .sellerSettlement(txn.settlementAmount())
                .sourceEndpoint(sourceEndpoint)
                .sourceWatermark(Instant.now())
                .build();
        orderServiceClient.upsertFinanceSnapshot(req);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static BigDecimal absNz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v.abs();
    }
}
