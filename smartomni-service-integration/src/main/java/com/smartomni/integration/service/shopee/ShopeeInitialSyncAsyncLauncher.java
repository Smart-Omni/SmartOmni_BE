package com.smartomni.integration.service.shopee;

import com.smartomni.common.exception.BusinessException;
import com.smartomni.common.tenant.TenantContext;
import com.smartomni.integration.entity.MarketplaceConnection;
import com.smartomni.integration.repository.MarketplaceConnectionRepository;
import com.smartomni.integration.service.catalog.ImportReport;
import com.smartomni.integration.service.catalog.ShopeeProductImportService;
import com.smartomni.integration.service.order.ShopeeOrderSyncService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Asynchronous post-OAuth bootstrap for a newly connected Shopee shop.
 * <p>
 * Runs catalog import first so {@code product_marketplace_links} exist before orders are ingested,
 * then batch-syncs historical orders, escrow finance snapshots ({@code order_finance_snapshots}),
 * and returns ({@code returns_refunds}) so Analytics (Revenue, Shop Health, AI Insights, Sales Calendar)
 * are populated from the first connection without requiring a second manual order sync.
 */
@Slf4j
@Component
public class ShopeeInitialSyncAsyncLauncher {

    private static final int INITIAL_ORDER_PAGE_SIZE = 50;

    private final MarketplaceConnectionRepository connectionRepository;
    private final ShopeeProductImportService productImportService;
    private final ShopeeOrderSyncService orderSyncService;
    private final TransactionTemplate transactionTemplate;
    private final Set<Long> inFlightConnections = ConcurrentHashMap.newKeySet();

    public ShopeeInitialSyncAsyncLauncher(MarketplaceConnectionRepository connectionRepository,
                                          ShopeeProductImportService productImportService,
                                          ShopeeOrderSyncService orderSyncService) {
        this(connectionRepository, productImportService, orderSyncService, null);
    }

    @Autowired
    public ShopeeInitialSyncAsyncLauncher(MarketplaceConnectionRepository connectionRepository,
                                          @Autowired(required = false) ShopeeProductImportService productImportService,
                                          @Autowired(required = false) ShopeeOrderSyncService orderSyncService,
                                          @Autowired(required = false) TransactionTemplate transactionTemplate) {
        this.connectionRepository = connectionRepository;
        this.productImportService = productImportService;
        this.orderSyncService = orderSyncService;
        this.transactionTemplate = transactionTemplate;
    }

    @Async
    public void launchAfterOAuth(Long tenantId, Long connectionId, String shopId, String role) {
        if (tenantId == null || connectionId == null) {
            return;
        }
        if (!inFlightConnections.add(connectionId)) {
            log.debug("Shopee initial sync already running: tenantId={}, connectionId={}", tenantId, connectionId);
            return;
        }
        String effectiveRole = (role == null || role.isBlank()) ? "TENANT_ADMIN" : role;
        log.info("Starting async Shopee initial sync after OAuth: tenantId={}, connectionId={}, shopId={}",
                tenantId, connectionId, shopId);
        try (var scope = TenantContext.openScope(tenantId, effectiveRole, null)) {
            MarketplaceConnection connection = loadConnection(connectionId);
            if (connection == null || connection.getStatus() != MarketplaceConnection.ConnectionStatus.CONNECTED) {
                log.warn("Skipping Shopee initial sync: connection not found or not CONNECTED (tenantId={}, connectionId={})",
                        tenantId, connectionId);
                return;
            }

            if (productImportService != null) {
                try {
                    productImportService.syncWarehouses(connection);
                } catch (Exception ex) {
                    log.warn("Shopee initial warehouse sync failed (continuing): tenantId={}, connectionId={}, error={}",
                            tenantId, connectionId, ex.getMessage());
                }

                try {
                    ImportReport report = productImportService.importProducts(connection);
                    log.info("Shopee initial catalog import finished: tenantId={}, connectionId={}, status={}, counters={}",
                            tenantId, connectionId, report.status(), report.counters());
                } catch (BusinessException be) {
                    if ("IMPORT_ALREADY_RUNNING".equals(be.getErrorCode())) {
                        log.info("Shopee initial catalog import skipped (already running): tenantId={}, connectionId={}",
                                tenantId, connectionId);
                    } else {
                        log.warn("Shopee initial catalog import business error (continuing to orders): tenantId={}, connectionId={}, error={}",
                                tenantId, connectionId, be.getMessage());
                    }
                } catch (Exception ex) {
                    log.error("Shopee initial catalog import failed (continuing to orders): tenantId={}, connectionId={}, error={}",
                            tenantId, connectionId, ex.getMessage(), ex);
                }
            }

            if (orderSyncService != null) {
                try {
                    var synced = orderSyncService.syncOrdersBatch(connection, null, null, null, INITIAL_ORDER_PAGE_SIZE);
                    log.info("Shopee initial order/finance/return sync completed: tenantId={}, connectionId={}, syncedOrders={}",
                            tenantId, connectionId, synced != null ? synced.size() : 0);
                } catch (Exception ex) {
                    log.error("Shopee initial order/finance/return sync failed: tenantId={}, connectionId={}, error={}",
                            tenantId, connectionId, ex.getMessage(), ex);
                }
            }
        } catch (Exception ex) {
            log.error("Async Shopee initial sync failed: tenantId={}, connectionId={}, shopId={}, error={}",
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
