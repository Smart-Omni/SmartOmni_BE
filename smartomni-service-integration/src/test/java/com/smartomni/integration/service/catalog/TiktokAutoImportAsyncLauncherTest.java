package com.smartomni.integration.service.catalog;

import com.smartomni.common.tenant.TenantContext;
import com.smartomni.integration.dto.tiktok.TiktokOrderSyncResponse;
import com.smartomni.integration.entity.MarketplaceConnection;
import com.smartomni.integration.entity.MarketplaceConnection.ConnectionStatus;
import com.smartomni.integration.repository.MarketplaceConnectionRepository;
import com.smartomni.integration.service.finance.MarketplaceFinanceSyncService;
import com.smartomni.integration.service.finance.MarketplaceFinanceSyncService.TiktokFinanceSyncSummary;
import com.smartomni.integration.service.tiktok.TiktokOrderSyncService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.*;

@DisplayName("TiktokAutoImportAsyncLauncher Tests")
class TiktokAutoImportAsyncLauncherTest {

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("Runs catalog auto-import, then historical order/return sync, then statement/unsettled finance backfill")
    void launchAfterOAuth_RunsCatalogOrdersAndFinanceInOrder() {
        TiktokAutoImportService autoImport = mock(TiktokAutoImportService.class);
        MarketplaceConnectionRepository repo = mock(MarketplaceConnectionRepository.class);
        TiktokOrderSyncService orderSync = mock(TiktokOrderSyncService.class);
        MarketplaceFinanceSyncService financeSync = mock(MarketplaceFinanceSyncService.class);

        MarketplaceConnection conn = connectedTiktok(10L, 55L, "SHOP-10");
        when(repo.findById(55L)).thenReturn(Optional.of(conn));
        when(orderSync.syncOrders(conn, null, null)).thenAnswer(inv -> {
            assertEquals(10L, TenantContext.getTenantId());
            return TiktokOrderSyncResponse.builder().totalFetched(12).enqueuedCount(12).failedCount(0).build();
        });
        when(financeSync.syncTiktokStatementsAndUnsettled(conn, null, null))
                .thenReturn(new TiktokFinanceSyncSummary(10, 2, 0));

        TiktokAutoImportAsyncLauncher launcher = new TiktokAutoImportAsyncLauncher(
                autoImport, repo, orderSync, financeSync, null);
        launcher.launchAfterOAuth(10L, 55L, "SHOP-10", "TENANT_ADMIN");

        InOrder inOrder = inOrder(autoImport, orderSync, financeSync);
        inOrder.verify(autoImport).autoImportForConnection(55L);
        inOrder.verify(orderSync).syncOrders(conn, null, null);
        inOrder.verify(financeSync).syncTiktokStatementsAndUnsettled(conn, null, null);
        assertNull(TenantContext.getTenantId());
    }

    @Test
    @DisplayName("Continues to order and finance sync even if catalog auto-import fails")
    void launchAfterOAuth_ContinuesWhenCatalogAutoImportFails() {
        TiktokAutoImportService autoImport = mock(TiktokAutoImportService.class);
        MarketplaceConnectionRepository repo = mock(MarketplaceConnectionRepository.class);
        TiktokOrderSyncService orderSync = mock(TiktokOrderSyncService.class);
        MarketplaceFinanceSyncService financeSync = mock(MarketplaceFinanceSyncService.class);

        MarketplaceConnection conn = connectedTiktok(10L, 55L, "SHOP-10");
        when(autoImport.autoImportForConnection(55L)).thenThrow(new RuntimeException("temporary catalog glitch"));
        when(repo.findById(55L)).thenReturn(Optional.of(conn));
        when(orderSync.syncOrders(conn, null, null))
                .thenReturn(TiktokOrderSyncResponse.builder().totalFetched(5).enqueuedCount(5).build());
        when(financeSync.syncTiktokStatementsAndUnsettled(conn, null, null))
                .thenReturn(new TiktokFinanceSyncSummary(5, 0, 0));

        TiktokAutoImportAsyncLauncher launcher = new TiktokAutoImportAsyncLauncher(
                autoImport, repo, orderSync, financeSync, null);
        launcher.launchAfterOAuth(10L, 55L, "SHOP-10", "TENANT_ADMIN");

        verify(orderSync, times(1)).syncOrders(conn, null, null);
        verify(financeSync, times(1)).syncTiktokStatementsAndUnsettled(conn, null, null);
    }

    private static MarketplaceConnection connectedTiktok(Long tenantId, Long id, String shopId) {
        MarketplaceConnection c = new MarketplaceConnection();
        c.setId(id);
        c.setTenantId(tenantId);
        c.setPlatform(MarketplaceConnection.Platform.TIKTOK_SHOP);
        c.setStatus(ConnectionStatus.CONNECTED);
        c.setShopId(shopId);
        return c;
    }
}
