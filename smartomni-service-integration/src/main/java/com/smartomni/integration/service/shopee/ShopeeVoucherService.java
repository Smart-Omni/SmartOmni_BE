package com.smartomni.integration.service.shopee;

import com.smartomni.common.exception.BusinessException;
import com.smartomni.integration.client.shopee.ShopeeApiException;
import com.smartomni.integration.client.shopee.ShopeeVoucherClient;
import com.smartomni.integration.client.shopee.ShopeeVoucherClient.AddVoucherCommand;
import com.smartomni.integration.client.shopee.ShopeeVoucherClient.ShopeeVoucher;
import com.smartomni.integration.dto.shopee.CreateShopeeVoucherRequest;
import com.smartomni.integration.dto.shopee.ShopeeVoucherDto;
import com.smartomni.integration.entity.MarketplaceConnection;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Tenant-facing Shopee voucher management backed live by Shopee Open API v2
 * ({@code add_voucher}, {@code get_voucher_list}, {@code get_voucher}, {@code end_voucher}).
 */
@Service
@RequiredArgsConstructor
public class ShopeeVoucherService {

    private static final Pattern CODE_PATTERN = Pattern.compile("^[A-Za-z0-9]{1,5}$");
    private static final Duration MAX_DURATION = Duration.ofDays(93);

    private final ShopeeTenantConnections tenantConnections;
    private final ShopeeVoucherClient voucherClient;

    public List<ShopeeVoucherDto> listVouchers(String status) {
        MarketplaceConnection connection = tenantConnections.requireConnected();
        try {
            return voucherClient.listVouchers(connection.getId(), status).stream()
                    .map(v -> hydrateIfMissingDetails(connection.getId(), v))
                    .map(ShopeeVoucherService::toDto)
                    .toList();
        } catch (ShopeeApiException ex) {
            throw translate(ex);
        }
    }

    private ShopeeVoucher hydrateIfMissingDetails(Long connectionId, ShopeeVoucher summary) {
        if (summary.displayChannelList() != null) {
            return summary;
        }
        try {
            return voucherClient.getVoucher(connectionId, summary.voucherId());
        } catch (ShopeeApiException ex) {
            return summary;
        }
    }

    public ShopeeVoucherDto getVoucher(long voucherId) {
        MarketplaceConnection connection = tenantConnections.requireConnected();
        try {
            return toDto(voucherClient.getVoucher(connection.getId(), voucherId));
        } catch (ShopeeApiException ex) {
            throw translate(ex);
        }
    }

    public ShopeeVoucherDto createVoucher(CreateShopeeVoucherRequest req) {
        MarketplaceConnection connection = tenantConnections.requireConnected();
        if (req == null) {
            throw invalid("Voucher request body is required");
        }
        String name = req.getVoucherName() == null ? "" : req.getVoucherName().trim();
        if (name.isEmpty()) {
            throw invalid("voucherName is required");
        }
        String code = req.getVoucherCode() == null ? "" : req.getVoucherCode().trim().toUpperCase(Locale.ROOT);
        if (!CODE_PATTERN.matcher(code).matches()) {
            throw invalid("voucherCode must be 1-5 alphanumeric characters (A-Z, 0-9)");
        }
        int rewardType = req.getRewardType() == null ? ShopeeVoucherClient.REWARD_PERCENTAGE : req.getRewardType();
        if (rewardType != ShopeeVoucherClient.REWARD_FIXED_AMOUNT && rewardType != ShopeeVoucherClient.REWARD_PERCENTAGE) {
            throw invalid("rewardType must be 1 (fixed amount) or 2 (percentage)");
        }
        BigDecimal minBasket = req.getMinBasketPrice() == null ? BigDecimal.ZERO : req.getMinBasketPrice();
        if (minBasket.signum() < 0) {
            throw invalid("minBasketPrice must be >= 0");
        }
        BigDecimal maxPrice = req.getMaxPrice();
        if (maxPrice != null && maxPrice.signum() < 0) {
            throw invalid("maxPrice must be >= 0");
        }
        if (rewardType == ShopeeVoucherClient.REWARD_PERCENTAGE) {
            if (req.getPercentage() == null || req.getPercentage() < 1 || req.getPercentage() > 100) {
                throw invalid("percentage must be a whole number between 1 and 100");
            }
        } else {
            if (req.getDiscountAmount() == null || req.getDiscountAmount().signum() <= 0) {
                throw invalid("discountAmount must be > 0 for fixed amount vouchers");
            }
            if (minBasket.signum() > 0 && req.getDiscountAmount().compareTo(minBasket) >= 0) {
                throw invalid("minBasketPrice must be greater than discountAmount when set");
            }
        }
        int usageQuantity = req.getUsageQuantity() == null ? 100 : req.getUsageQuantity();
        if (usageQuantity < 1) {
            throw invalid("usageQuantity must be >= 1");
        }
        Instant now = Instant.now();
        Instant start = req.getStartTime() != null ? req.getStartTime() : now;
        Instant end = req.getEndTime() != null ? req.getEndTime() : start.plus(Duration.ofDays(30));
        if (!end.isAfter(start)) {
            throw invalid("endTime must be after startTime");
        }
        if (Duration.between(start, end).compareTo(MAX_DURATION) > 0) {
            throw invalid("Shopee voucher duration cannot exceed 93 days");
        }
        boolean isPrivate = "private".equalsIgnoreCase(req.getVisibility());
        List<Integer> channels = isPrivate ? List.of() : List.of(1);

        try {
            long voucherId = voucherClient.addVoucher(connection.getId(), new AddVoucherCommand(
                    name,
                    code,
                    ShopeeVoucherClient.SHOP_VOUCHER,
                    rewardType,
                    usageQuantity,
                    minBasket,
                    rewardType == ShopeeVoucherClient.REWARD_FIXED_AMOUNT ? req.getDiscountAmount() : null,
                    rewardType == ShopeeVoucherClient.REWARD_PERCENTAGE ? req.getPercentage() : null,
                    rewardType == ShopeeVoucherClient.REWARD_PERCENTAGE && maxPrice != null && maxPrice.signum() > 0 ? maxPrice : null,
                    start.getEpochSecond(),
                    end.getEpochSecond(),
                    channels
            ));
            return toDto(voucherClient.getVoucher(connection.getId(), voucherId));
        } catch (ShopeeApiException ex) {
            throw translate(ex);
        }
    }

    public ShopeeVoucherDto endVoucher(long voucherId) {
        MarketplaceConnection connection = tenantConnections.requireConnected();
        try {
            voucherClient.endVoucher(connection.getId(), voucherId);
            return toDto(voucherClient.getVoucher(connection.getId(), voucherId));
        } catch (ShopeeApiException ex) {
            throw translate(ex);
        }
    }

    private static ShopeeVoucherDto toDto(ShopeeVoucher v) {
        Instant now = Instant.now();
        Instant start = v.startTime() > 0 ? Instant.ofEpochSecond(v.startTime()) : null;
        Instant end = v.endTime() > 0 ? Instant.ofEpochSecond(v.endTime()) : null;
        String status = "ONGOING";
        if (start != null && now.isBefore(start)) {
            status = "UPCOMING";
        } else if (end != null && now.isAfter(end)) {
            status = "EXPIRED";
        }
        boolean isPrivate = v.displayChannelList() != null && v.displayChannelList().isEmpty();
        boolean isLoyalty = v.name() != null && v.name().startsWith("SmartOmni ");
        return ShopeeVoucherDto.builder()
                .voucherId(v.voucherId())
                .voucherCode(v.code())
                .voucherName(v.name())
                .voucherType(v.voucherType())
                .rewardType(v.rewardType())
                .usageQuantity(v.usageQuantity())
                .currentUsage(v.currentUsage())
                .minBasketPrice(v.minBasketPrice())
                .discountAmount(v.discountAmount())
                .percentage(v.percentage())
                .maxPrice(v.maxPrice())
                .startTime(start)
                .endTime(end)
                .status(status)
                .displayChannelList(v.displayChannelList())
                .privateVoucher(isPrivate || isLoyalty)
                .smartomniLoyalty(isLoyalty)
                .build();
    }

    private static BusinessException invalid(String message) {
        return new BusinessException(message, HttpStatus.BAD_REQUEST, "INVALID_SHOPEE_VOUCHER");
    }

    private static BusinessException translate(ShopeeApiException ex) {
        HttpStatus status = ex.isTransientFailure() || ex.getHttpStatus() >= 500
                ? HttpStatus.BAD_GATEWAY : HttpStatus.BAD_REQUEST;
        String code = ex.getErrorCode() != null && !ex.getErrorCode().isBlank()
                ? ex.getErrorCode() : "SHOPEE_VOUCHER_ERROR";
        return new BusinessException(ex.getMessage(), status, code);
    }
}
