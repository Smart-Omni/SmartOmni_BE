package com.smartomni.integration.service.catalog;

import com.smartomni.common.tenant.TenantContext;
import com.smartomni.integration.entity.MarketplaceConnection;
import com.smartomni.integration.repository.MarketplaceConnectionRepository;
import com.smartomni.integration.service.finance.MarketplaceFinanceSyncService;
import com.smartomni.integration.service.tiktok.TiktokOrderSyncService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Asynchronous launcher for post-OAuth TikTok Shop bootstrap.
 * <p>
 * Runs WF-01 catalog auto-import first so {@code product_marketplace_links} exist before orders are ingested,
 * then backfills historical orders, per-order & statement finance snapshots ({@code order_finance_snapshots}),
 * and returns ({@code returns_refunds}) so Analytics (Revenue, Shop Health, AI Insights, Sales Calendar)
 * are populated from the first connection without requiring a second manual order sync.
 */
@Slf4j
@Component
public class TiktokAutoImportAsyncLauncher {

    private final TiktokAutoImportService autoImportService;
    private final MarketplaceConnectionRepository connectionRepository;
    private final TiktokOrderSyncService orderSyncService;
    private final MarketplaceFinanceSyncService financeSyncService;
    private final TransactionTemplate transactionTemplate;
    private final Set<Long> inFlightConnections = ConcurrentHashMap.newKeySet();

    public TiktokAutoImportAsyncLauncher(TiktokAutoImportService autoImportService) {
        this(autoImportService, null, null, null, null);
    }

    @Autowired
    public TiktokAutoImportAsyncLauncher(TiktokAutoImportService autoImportService,
                                         @Autowired(required = false) MarketplaceConnectionRepository connectionRepository,
                                         @Autowired(required = false) TiktokOrderSyncService orderSyncService,
                                         @Autowired(required = false) MarketplaceFinanceSyncService financeSyncService,
                                         @Autowired(required = false) TransactionTemplate transactionTemplate) {
        this.autoImportService = autoImportService;
        this.connectionRepository = connectionRepository;
        this.orderSyncService = orderSyncService;
        this.financeSyncService = financeSyncService;
        this.transactionTemplate = transactionTemplate;
    }

    @Async
    public void launchAfterOAuth(Long tenantId, Long connectionId, String shopId, String role) {
        if (tenantId == null || connectionId == null) {
            return;
        }
        if (!inFlightConnections.add(connectionId)) {
            log.debug("TikTok initial sync already running: tenantId={}, connectionId={}", tenantId, connectionId);
            return;
        }
        String effectiveRole = (role == null || role.isBlank()) ? "TENANT_ADMIN" : role;
        log.info("Starting async TikTok initial sync after OAuth: tenantId={}, connectionId={}, shopId={}",
                tenantId, connectionId, shopId);
        try (var scope = TenantContext.openScope(tenantId, effectiveRole, null)) {
            if (autoImportService != null) {
                try {
                    autoImportService.autoImportForConnection(connectionId);
                } catch (Exception ex) {
                    log.error("Async WF-01 TikTok auto-import failed (continuing to orders): tenantId={}, connectionId={}, shopId={}, error={}",
                            tenantId, connectionId, shopId, ex.getMessage(), ex);
                }
            }

            MarketplaceConnection connection = loadConnection(connectionId);
            if (connection == null || connection.getStatus() != MarketplaceConnection.ConnectionStatus.CONNECTED) {
                log.debug("Skipping TikTok post-OAuth order/finance sync: connection unavailable or not CONNECTED (connectionId={})",
                        connectionId);
                return;
            }

            if (orderSyncService != null) {
                try {
                    var summary = orderSyncService.syncOrders(connection, null, null);
                    log.info("TikTok initial order/finance/return sync completed: tenantId={}, connectionId={}, fetched={}, enqueued={}, failed={}",
                            tenantId, connectionId,
                            summary != null ? summary.getTotalFetched() : 0,
                            summary != null ? summary.getEnqueuedCount() : 0,
                            summary != null ? summary.getFailedCount() : 0);
                } catch (Exception ex) {
                    log.error("TikTok initial order/finance/return sync failed: tenantId={}, connectionId={}, error={}",
                            tenantId, connectionId, ex.getMessage(), ex);
                }
            }

            if (financeSyncService != null) {
                try {
                    var financeSummary = financeSyncService.syncTiktokStatementsAndUnsettled(connection, null, null);
                    log.info("TikTok initial statements/unsettled finance backfill completed: tenantId={}, connectionId={}, settled={}, unsettled={}, failed={}",
                            tenantId, connectionId,
                            financeSummary.settledSynced(), financeSummary.unsettledSynced(), financeSummary.failed());
                } catch (Exception ex) {
                    log.warn("TikTok initial statements/unsettled finance backfill skipped: tenantId={}, connectionId={}, error={}",
                            tenantId, connectionId, ex.getMessage());
                }
            }
        } catch (Exception ex) {
            log.error("Async TikTok initial sync failed: tenantId={}, connectionId={}, shopId={}, error={}",
                    tenantId, connectionId, shopId, ex.getMessage(), ex);
        } finally {
            inFlightConnections.remove(connectionId);
        }
    }

    private MarketplaceConnection loadConnection(Long connectionId) {
        if (connectionRepository == null) {
            return null;
        }
        if (transactionTemplate != null) {
            return transactionTemplate.execute(status -> connectionRepository.findById(connectionId).orElse(null));
        }
        return connectionRepository.findById(connectionId).orElse(null);
    }
}
