package com.smartomni.integration.service.shopee;

import com.smartomni.common.exception.BusinessException;
import com.smartomni.common.tenant.TenantContext;
import com.smartomni.integration.entity.MarketplaceConnection;
import com.smartomni.integration.entity.MarketplaceConnection.ConnectionStatus;
import com.smartomni.integration.repository.MarketplaceConnectionRepository;
import com.smartomni.integration.service.catalog.ImportReport;
import com.smartomni.integration.service.catalog.ShopeeProductImportService;
import com.smartomni.integration.service.order.ShopeeOrderSyncService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@DisplayName("ShopeeInitialSyncAsyncLauncher Tests")
class ShopeeInitialSyncAsyncLauncherTest {

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("Runs warehouse + catalog import before batch order/finance/return sync inside tenant scope")
    void launchAfterOAuth_RunsCatalogThenOrdersInOrder() {
        MarketplaceConnectionRepository repo = mock(MarketplaceConnectionRepository.class);
        ShopeeProductImportService productImport = mock(ShopeeProductImportService.class);
        ShopeeOrderSyncService orderSync = mock(ShopeeOrderSyncService.class);

        MarketplaceConnection conn = connectedShopee(10L, 88L, "727720655");
        when(repo.findById(88L)).thenReturn(Optional.of(conn));
        when(productImport.importProducts(conn)).thenAnswer(inv -> {
            assertEquals(10L, TenantContext.getTenantId());
            return mock(ImportReport.class);
        });
        when(orderSync.syncOrdersBatch(conn, null, null, null, 50)).thenAnswer(inv -> {
            assertEquals(10L, TenantContext.getTenantId());
            return List.of();
        });

        ShopeeInitialSyncAsyncLauncher launcher = new ShopeeInitialSyncAsyncLauncher(repo, productImport, orderSync);
        launcher.launchAfterOAuth(10L, 88L, "727720655", "TENANT_ADMIN");

        InOrder inOrder = inOrder(productImport, orderSync);
        inOrder.verify(productImport).syncWarehouses(conn);
        inOrder.verify(productImport).importProducts(conn);
        inOrder.verify(orderSync).syncOrdersBatch(conn, null, null, null, 50);
        assertNull(TenantContext.getTenantId());
    }

    @Test
    @DisplayName("Still syncs historical orders and finance when catalog import is already running")
    void launchAfterOAuth_ContinuesToOrdersWhenCatalogImportAlreadyRunning() {
        MarketplaceConnectionRepository repo = mock(MarketplaceConnectionRepository.class);
        ShopeeProductImportService productImport = mock(ShopeeProductImportService.class);
        ShopeeOrderSyncService orderSync = mock(ShopeeOrderSyncService.class);

        MarketplaceConnection conn = connectedShopee(10L, 88L, "727720655");
        when(repo.findById(88L)).thenReturn(Optional.of(conn));
        when(productImport.importProducts(conn))
                .thenThrow(new BusinessException("Already running", HttpStatus.CONFLICT, "IMPORT_ALREADY_RUNNING"));
        when(orderSync.syncOrdersBatch(conn, null, null, null, 50)).thenReturn(List.of());

        ShopeeInitialSyncAsyncLauncher launcher = new ShopeeInitialSyncAsyncLauncher(repo, productImport, orderSync);
        launcher.launchAfterOAuth(10L, 88L, "727720655", "TENANT_ADMIN");

        verify(orderSync, times(1)).syncOrdersBatch(conn, null, null, null, 50);
    }

    @Test
    @DisplayName("Skips sync when connection is not CONNECTED")
    void launchAfterOAuth_SkipsWhenNotConnected() {
        MarketplaceConnectionRepository repo = mock(MarketplaceConnectionRepository.class);
        ShopeeProductImportService productImport = mock(ShopeeProductImportService.class);
        ShopeeOrderSyncService orderSync = mock(ShopeeOrderSyncService.class);

        MarketplaceConnection conn = connectedShopee(10L, 88L, "727720655");
        conn.setStatus(ConnectionStatus.DISCONNECTED);
        when(repo.findById(88L)).thenReturn(Optional.of(conn));

        ShopeeInitialSyncAsyncLauncher launcher = new ShopeeInitialSyncAsyncLauncher(repo, productImport, orderSync);
        launcher.launchAfterOAuth(10L, 88L, "727720655", "TENANT_ADMIN");

        verifyNoInteractions(productImport, orderSync);
    }

    private static MarketplaceConnection connectedShopee(Long tenantId, Long id, String shopId) {
        MarketplaceConnection c = new MarketplaceConnection();
        c.setId(id);
        c.setTenantId(tenantId);
        c.setPlatform(MarketplaceConnection.Platform.SHOPEE);
        c.setStatus(ConnectionStatus.CONNECTED);
        c.setShopId(shopId);
        return c;
    }
}
