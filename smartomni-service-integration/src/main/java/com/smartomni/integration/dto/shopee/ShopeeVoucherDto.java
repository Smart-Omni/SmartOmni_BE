package com.smartomni.integration.dto.shopee;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ShopeeVoucherDto {
    private Long voucherId;
    private String voucherCode;
    private String voucherName;
    private Integer voucherType;
    private Integer rewardType;
    private Integer usageQuantity;
    private Integer currentUsage;
    private BigDecimal minBasketPrice;
    private BigDecimal discountAmount;
    private Integer percentage;
    private BigDecimal maxPrice;
    private Instant startTime;
    private Instant endTime;
    private String status;
    private List<Integer> displayChannelList;
    private boolean privateVoucher;
    private boolean smartomniLoyalty;
}
