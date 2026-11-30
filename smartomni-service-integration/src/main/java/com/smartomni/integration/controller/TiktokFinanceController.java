package com.smartomni.integration.controller;

import com.smartomni.common.dto.ApiResponse;
import com.smartomni.integration.client.tiktok.TiktokApiException;
import com.smartomni.integration.client.tiktok.TiktokFinanceClient;
import com.smartomni.integration.client.tiktok.TiktokFinanceClient.OrderStatementTransaction;
import com.smartomni.integration.client.tiktok.TiktokFinanceClient.StatementListResult;
import com.smartomni.integration.client.tiktok.TiktokFinanceClient.StatementSummary;
import com.smartomni.integration.client.tiktok.TiktokFinanceClient.TiktokEscrowDetail;
import com.smartomni.integration.client.tiktok.TiktokFinanceClient.TiktokSettlementListResult;
import com.smartomni.integration.client.tiktok.TiktokFinanceClient.TiktokSettlementSummary;
import com.smartomni.integration.entity.MarketplaceConnection;
import com.smartomni.integration.service.catalog.TiktokTenantConnections;
import com.smartomni.integration.service.finance.MarketplaceFinanceSyncService;
import com.smartomni.integration.service.finance.MarketplaceFinanceSyncService.TiktokFinanceSyncSummary;
import com.smartomni.integration.service.tiktok.TiktokFinanceEstimateService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;

/**
 * Controller exposing TikTok Shop finance, settlement statements, itemized order escrow, and backfill sync (UC-TK-05).
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/tiktok/finance")
@PreAuthorize("hasAnyRole('TENANT_ADMIN', 'MANAGER')")
public class TiktokFinanceController {

    private final TiktokTenantConnections tenantConnections;
    private final TiktokFinanceClient financeClient;
    private final TiktokFinanceEstimateService estimateService;
    private final MarketplaceFinanceSyncService financeSyncService;

    public TiktokFinanceController(TiktokTenantConnections tenantConnections,
                                   TiktokFinanceClient financeClient,
                                   TiktokFinanceEstimateService estimateService) {
        this(tenantConnections, financeClient, estimateService, null);
    }

    @Autowired
    public TiktokFinanceController(TiktokTenantConnections tenantConnections,
                                   TiktokFinanceClient financeClient,
                                   TiktokFinanceEstimateService estimateService,
                                   @Autowired(required = false) MarketplaceFinanceSyncService financeSyncService) {
        this.tenantConnections = tenantConnections;
        this.financeClient = financeClient;
        this.estimateService = estimateService;
        this.financeSyncService = financeSyncService;
    }

    /**
     * Reads live daily settlement statements from TikTok Shop ({@code GET /finance/202309/statements}).
     * Falls back to {@link TiktokFinanceEstimateService} ({@code estimated=true, source=ESTIMATED_FROM_ORDERS})
     * when the TikTok Finance API is unavailable (403 missing scope or 404 unsupported).
     */
    @io.swagger.v3.oas.annotations.Operation(summary = "TikTok settlement statements (with order-estimate fallback)",
            description = "Reads daily statements from GET /finance/202309/statements; falls back to ESTIMATED_FROM_ORDERS on 403/404.")
    @GetMapping("/settlements")
    public ResponseEntity<ApiResponse<TiktokSettlementListResult>> getSettlements(
            @RequestParam(required = false) Long fromDate,
            @RequestParam(required = false) Long toDate,
            @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(required = false) String pageToken) {

        MarketplaceConnection connection = tenantConnections.requireConnected();
        try {
            StatementListResult live = financeClient.getStatements(connection.getId(), fromDate, toDate, pageSize, pageToken);
            if (live != null) {
                List<TiktokSettlementSummary> rows = live.statements().stream()
                        .map(this::toSettlementSummary)
                        .toList();
                String next = (live.nextPageToken() != null && !live.nextPageToken().isBlank()) ? live.nextPageToken() : null;
                TiktokSettlementListResult result = new TiktokSettlementListResult(
                        rows, next, live.totalCount(), false, TiktokFinanceClient.SOURCE_STATEMENT_TRANSACTIONS, null);
                return ResponseEntity.ok(ApiResponse.success(result));
            }
        } catch (TiktokApiException ex) {
            if (isFallbackStatus(ex)) {
                log.info("TikTok live statements unavailable (status={}), falling back to order estimate: connectionId={}",
                        ex.getHttpStatus(), connection.getId());
            } else {
                throw ex;
            }
        }

        log.info("Estimating TikTok settlements from orders: connectionId={}, fromDate={}, toDate={}",
                connection.getId(), fromDate, toDate);
        return ResponseEntity.ok(ApiResponse.success(estimateService.estimate(connection.getId(), fromDate, toDate)));
    }

    /**
     * Itemized escrow and fee breakdown of one TikTok order: merges {@code GET /order/202407/orders/{id}/price_detail}
     * with live {@code GET /finance/202501/orders/{id}/statement_transactions}. Falls back to price_detail-only
     * ({@code source=ORDER_PRICE_DETAIL}) when the Finance API returns 403/404.
     */
    @io.swagger.v3.oas.annotations.Operation(summary = "TikTok order escrow and fee breakdown",
            description = "Enriches order price_detail with live statement_transactions fees and settlement; falls back to ORDER_PRICE_DETAIL on 403/404.")
    @GetMapping("/escrow/{orderId}")
    public ResponseEntity<ApiResponse<TiktokEscrowDetail>> getEscrowDetail(
            @PathVariable String orderId) {

        MarketplaceConnection connection = tenantConnections.requireConnected();
        log.info("Fetching TikTok escrow detail: connectionId={}, orderId={}", connection.getId(), orderId);

        TiktokEscrowDetail priceDetail = financeClient.getEscrowDetail(connection.getId(), orderId);
        try {
            OrderStatementTransaction txn = financeClient.getOrderStatementTransaction(connection.getId(), orderId);
            if (txn != null && txn.settlementAmount() != null) {
                BigDecimal commission = absOrNull(txn.platformCommissionAmount());
                BigDecimal service = sumAbsOrNull(txn.serviceFeeAmount(), txn.orderProcessingFeeAmount());
                BigDecimal transaction = absOrNull(txn.transactionFeeAmount());
                BigDecimal refund = absOrNull(txn.customerRefundAmount());
                TiktokEscrowDetail enriched = new TiktokEscrowDetail(
                        priceDetail.orderId(),
                        txn.settlementAmount(),
                        priceDetail.buyerTotalAmount(),
                        priceDetail.orderOriginalPrice(),
                        priceDetail.platformDiscount(),
                        priceDetail.sellerDiscount(),
                        commission,
                        service,
                        transaction,
                        priceDetail.shippingFee(),
                        refund,
                        txn.currency() != null ? txn.currency() : priceDetail.currency(),
                        priceDetail.paymentMethod(),
                        priceDetail.order(),
                        priceDetail.lineItems(),
                        TiktokFinanceClient.SOURCE_STATEMENT_TRANSACTIONS);
                return ResponseEntity.ok(ApiResponse.success(enriched));
            }
        } catch (TiktokApiException ex) {
            if (isFallbackStatus(ex)) {
                log.info("TikTok live order statement_transactions unavailable (status={}), returning price_detail: orderId={}",
                        ex.getHttpStatus(), orderId);
            } else {
                throw ex;
            }
        }
        return ResponseEntity.ok(ApiResponse.success(priceDetail));
    }

    /**
     * Backfills {@code order_finance_snapshots} from TikTok settled statements (202309 + 202501) and unsettled
     * transactions (202507) for the current tenant's connected TikTok shop.
     */
    @io.swagger.v3.oas.annotations.Operation(summary = "Sync TikTok finance snapshots (backfill)",
            description = "Pulls settled statement transactions and unsettled orders from TikTok Finance API and upserts order_finance_snapshots.")
    @PostMapping("/sync")
    public ResponseEntity<ApiResponse<TiktokFinanceSyncSummary>> syncFinanceSnapshots(
            @RequestParam(required = false) Long fromDate,
            @RequestParam(required = false) Long toDate) {

        MarketplaceConnection connection = tenantConnections.requireConnected();
        TiktokFinanceSyncSummary summary = financeSyncService != null
                ? financeSyncService.syncTiktokStatementsAndUnsettled(connection, fromDate, toDate)
                : new TiktokFinanceSyncSummary(0, 0, 0);
        return ResponseEntity.ok(ApiResponse.success("TikTok finance snapshots synced", summary));
    }

    private TiktokSettlementSummary toSettlementSummary(StatementSummary st) {
        Long paidTime = "PAID".equalsIgnoreCase(st.paymentStatus()) ? st.statementTime() : null;
        return new TiktokSettlementSummary(
                st.id(),
                st.statementTime(),
                st.settlementAmount() != null ? st.settlementAmount() : BigDecimal.ZERO,
                st.currency() != null ? st.currency() : "VND",
                st.paymentStatus() != null ? st.paymentStatus() : "PAID",
                paidTime);
    }

    private static boolean isFallbackStatus(TiktokApiException ex) {
        return ex.getHttpStatus() == 403 || ex.getHttpStatus() == 404;
    }

    private static BigDecimal absOrNull(BigDecimal v) {
        return v == null ? null : v.abs();
    }

    private static BigDecimal sumAbsOrNull(BigDecimal a, BigDecimal b) {
        if (a == null && b == null) return null;
        return (a == null ? BigDecimal.ZERO : a.abs()).add(b == null ? BigDecimal.ZERO : b.abs());
    }
}

