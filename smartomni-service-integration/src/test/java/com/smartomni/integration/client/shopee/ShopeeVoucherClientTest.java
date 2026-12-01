package com.smartomni.integration.client.shopee;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartomni.integration.service.shopee.ShopeeShopApiExecutor;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ShopeeVoucherClientTest {

    private final ShopeeShopApiExecutor executor = mock(ShopeeShopApiExecutor.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final ShopeeVoucherClient client = new ShopeeVoucherClient(executor, mapper);

    @Test
    void addPercentVoucherSendsPrivateChannelListAndLimits() throws Exception {
        when(executor.call(eq(10L), eq("POST"), eq("/api/v2/voucher/add_voucher"), eq(Map.of()), any()))
                .thenReturn(mapper.readTree("{\"voucher_id\": 901}"));

        long id = client.addPercentVoucher(10L, "SmartOmni Gold #k1", "AB12C",
                new BigDecimal("15"), new BigDecimal("200000"), new BigDecimal("50000"), 1000L, 5000L);

        assertThat(id).isEqualTo(901L);
        ArgumentCaptor<String> bodyCap = ArgumentCaptor.forClass(String.class);
        verify(executor).call(eq(10L), eq("POST"), eq("/api/v2/voucher/add_voucher"), eq(Map.of()), bodyCap.capture());
        JsonNode sent = mapper.readTree(bodyCap.getValue());
        assertThat(sent.path("voucher_name").asText()).isEqualTo("SmartOmni Gold #k1");
        assertThat(sent.path("voucher_code").asText()).isEqualTo("AB12C");
        assertThat(sent.path("voucher_type").asInt()).isEqualTo(1);
        assertThat(sent.path("reward_type").asInt()).isEqualTo(2);
        assertThat(sent.path("usage_quantity").asInt()).isEqualTo(1);
        assertThat(sent.path("percentage").asInt()).isEqualTo(15);
        assertThat(sent.path("min_basket_price").decimalValue()).isEqualByComparingTo("200000");
        assertThat(sent.path("max_price").decimalValue()).isEqualByComparingTo("50000");
        assertThat(sent.path("display_channel_list").isArray()).isTrue();
        assertThat(sent.path("display_channel_list")).isEmpty();
    }

    @Test
    void addPercentVoucherOmitsMaxPriceWhenUncappedAndRejectsZeroVoucherId() throws Exception {
        when(executor.call(eq(10L), eq("POST"), eq("/api/v2/voucher/add_voucher"), eq(Map.of()), any()))
                .thenReturn(mapper.readTree("{\"voucher_id\": 0}"));

        assertThatThrownBy(() -> client.addPercentVoucher(10L, "SmartOmni Gold #k2", "CD34E",
                new BigDecimal("10"), null, BigDecimal.ZERO, 1000L, 5000L))
                .isInstanceOf(ShopeeApiException.class);

        ArgumentCaptor<String> bodyCap = ArgumentCaptor.forClass(String.class);
        verify(executor).call(eq(10L), eq("POST"), eq("/api/v2/voucher/add_voucher"), eq(Map.of()), bodyCap.capture());
        JsonNode sent = mapper.readTree(bodyCap.getValue());
        assertThat(sent.has("max_price")).isFalse();
        assertThat(sent.path("min_basket_price").decimalValue()).isEqualByComparingTo("0");
    }

    @Test
    void listVouchersPaginatesAndFindByCodeMatchesCaseInsensitively() throws Exception {
        when(executor.call(eq(10L), eq("GET"), eq("/api/v2/voucher/get_voucher_list"),
                eq(Map.of("status", "all", "page_no", "1", "page_size", "100")), eq(null)))
                .thenReturn(mapper.readTree("""
                        {"more": true, "voucher_list": [
                          {"voucher_id": 1, "voucher_code": "AAA11", "voucher_name": "First", "percentage": 10, "usage_quantity": 5, "current_usage": 2}
                        ]}"""));
        when(executor.call(eq(10L), eq("GET"), eq("/api/v2/voucher/get_voucher_list"),
                eq(Map.of("status", "all", "page_no", "2", "page_size", "100")), eq(null)))
                .thenReturn(mapper.readTree("""
                        {"more": false, "voucher_list": [
                          {"voucher_id": 2, "voucher_code": "BBB22", "voucher_name": "SmartOmni Gold #req", "percentage": 20, "usage_quantity": 1, "current_usage": 1}
                        ]}"""));

        List<ShopeeVoucherClient.ShopeeVoucher> all = client.listVouchers(10L, "all");
        assertThat(all).hasSize(2);
        assertThat(client.findByCode(10L, "bbb22")).isPresent()
                .get()
                .extracting(ShopeeVoucherClient.ShopeeVoucher::voucherId, ShopeeVoucherClient.ShopeeVoucher::currentUsage)
                .containsExactly(2L, 1);
    }

    @Test
    void getVoucherAndEndVoucherCallExpectedEndpoints() throws Exception {
        when(executor.call(eq(10L), eq("GET"), eq("/api/v2/voucher/get_voucher"),
                eq(Map.of("voucher_id", "77")), eq(null)))
                .thenReturn(mapper.readTree("""
                        {"voucher_id": 77, "voucher_code": "VIP77", "voucher_name": "VIP",
                         "reward_type": 2, "percentage": 25, "max_price": 100000, "min_basket_price": 500000,
                         "usage_quantity": 10, "current_usage": 3, "display_channel_list": []}"""));
        when(executor.call(eq(10L), eq("POST"), eq("/api/v2/voucher/end_voucher"), eq(Map.of()), any()))
                .thenReturn(mapper.readTree("{\"voucher_id\": 77}"));

        ShopeeVoucherClient.ShopeeVoucher detail = client.getVoucher(10L, 77L);
        assertThat(detail.code()).isEqualTo("VIP77");
        assertThat(detail.maxPrice()).isEqualByComparingTo("100000");
        assertThat(detail.minBasketPrice()).isEqualByComparingTo("500000");
        assertThat(detail.displayChannelList()).isEmpty();
        assertThat(client.endVoucher(10L, 77L)).isEqualTo(77L);
    }
}
