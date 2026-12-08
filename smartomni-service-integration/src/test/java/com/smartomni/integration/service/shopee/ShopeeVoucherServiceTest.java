package com.smartomni.integration.service.shopee;

import com.smartomni.common.exception.BusinessException;
import com.smartomni.integration.client.shopee.ShopeeVoucherClient;
import com.smartomni.integration.client.shopee.ShopeeVoucherClient.ShopeeVoucher;
import com.smartomni.integration.dto.shopee.CreateShopeeVoucherRequest;
import com.smartomni.integration.dto.shopee.ShopeeVoucherDto;
import com.smartomni.integration.entity.MarketplaceConnection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ShopeeVoucherServiceTest {

    private final ShopeeTenantConnections connections = mock(ShopeeTenantConnections.class);
    private final ShopeeVoucherClient client = mock(ShopeeVoucherClient.class);
    private final ShopeeVoucherService service = new ShopeeVoucherService(connections, client);

    @BeforeEach
    void setUp() {
        MarketplaceConnection c = new MarketplaceConnection();
        c.setId(20L);
        c.setTenantId(1L);
        c.setPlatform(MarketplaceConnection.Platform.SHOPEE);
        c.setStatus(MarketplaceConnection.ConnectionStatus.CONNECTED);
        when(connections.requireConnected()).thenReturn(c);
    }

    @Test
    void createsPercentageVoucherWithMinSpendAndMaxCap() {
        Instant start = Instant.now();
        Instant end = start.plusSeconds(86400 * 10);
        when(client.addVoucher(eq(20L), any())).thenReturn(88L);
        when(client.getVoucher(20L, 88L)).thenReturn(new ShopeeVoucher(
                88L, "VIP10", "VIP 10%", 1, 2, 50, 0,
                start.getEpochSecond(), end.getEpochSecond(),
                new BigDecimal("200000"), null, 10, new BigDecimal("50000"), List.of()));

        ShopeeVoucherDto created = service.createVoucher(CreateShopeeVoucherRequest.builder()
                .voucherName("VIP 10%")
                .voucherCode("vip10")
                .rewardType(2)
                .percentage(10)
                .minBasketPrice(new BigDecimal("200000"))
                .maxPrice(new BigDecimal("50000"))
                .usageQuantity(50)
                .visibility("private")
                .startTime(start)
                .endTime(end)
                .build());

        assertThat(created.getVoucherId()).isEqualTo(88L);
        assertThat(created.isPrivateVoucher()).isTrue();
        ArgumentCaptor<ShopeeVoucherClient.AddVoucherCommand> cap = ArgumentCaptor.forClass(ShopeeVoucherClient.AddVoucherCommand.class);
        verify(client).addVoucher(eq(20L), cap.capture());
        assertThat(cap.getValue().voucherCode()).isEqualTo("VIP10");
        assertThat(cap.getValue().minBasketPrice()).isEqualByComparingTo("200000");
        assertThat(cap.getValue().maxPrice()).isEqualByComparingTo("50000");
        assertThat(cap.getValue().displayChannelList()).isEmpty();
    }

    @Test
    void rejectsInvalidCodeAndInvalidFixedAmountLimit() {
        assertThatThrownBy(() -> service.createVoucher(CreateShopeeVoucherRequest.builder()
                .voucherName("Bad").voucherCode("TOOLONG").percentage(10).build()))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("1-5 alphanumeric");

        assertThatThrownBy(() -> service.createVoucher(CreateShopeeVoucherRequest.builder()
                .voucherName("Bad Fix").voucherCode("FIX50").rewardType(1)
                .discountAmount(new BigDecimal("50000")).minBasketPrice(new BigDecimal("40000")).build()))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("minBasketPrice");
    }

    @Test
    void listVouchersHydratesDetailsWhenListOmitsDisplayChannels() {
        Instant start = Instant.now().minusSeconds(60);
        Instant end = start.plusSeconds(86400);
        ShopeeVoucher privateSummary = new ShopeeVoucher(
                101L, "PRIV1", "Private VIP", 1, 2, 50, 0,
                start.getEpochSecond(), end.getEpochSecond(),
                BigDecimal.ZERO, null, 15, null, null);
        ShopeeVoucher privateDetail = new ShopeeVoucher(
                101L, "PRIV1", "Private VIP", 1, 2, 50, 0,
                start.getEpochSecond(), end.getEpochSecond(),
                new BigDecimal("100000"), null, 15, new BigDecimal("30000"), List.of());
        ShopeeVoucher publicWithChannels = new ShopeeVoucher(
                102L, "PUB10", "Public Sale", 1, 2, 100, 2,
                start.getEpochSecond(), end.getEpochSecond(),
                BigDecimal.ZERO, null, 10, null, List.of(1));

        when(client.listVouchers(20L, "all")).thenReturn(List.of(privateSummary, publicWithChannels));
        when(client.getVoucher(20L, 101L)).thenReturn(privateDetail);

        List<ShopeeVoucherDto> list = service.listVouchers("all");

        assertThat(list).hasSize(2);
        assertThat(list.get(0).getVoucherId()).isEqualTo(101L);
        assertThat(list.get(0).isPrivateVoucher()).isTrue();
        assertThat(list.get(0).getDisplayChannelList()).isEmpty();
        assertThat(list.get(0).getMinBasketPrice()).isEqualByComparingTo("100000");
        assertThat(list.get(0).getMaxPrice()).isEqualByComparingTo("30000");

        assertThat(list.get(1).getVoucherId()).isEqualTo(102L);
        assertThat(list.get(1).isPrivateVoucher()).isFalse();
        assertThat(list.get(1).getDisplayChannelList()).containsExactly(1);

        verify(client).getVoucher(20L, 101L);
        verify(client, never()).getVoucher(20L, 102L);
    }
}
