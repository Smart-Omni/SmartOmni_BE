package com.smartomni.integration.client.shopee;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.smartomni.integration.service.shopee.ShopeeShopApiExecutor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Shopee Open API v2 voucher endpoints (add_voucher, get_voucher_list, get_voucher, end_voucher). */
@Component
public class ShopeeVoucherClient {

    /** Shopee reward_type: 1 = fixed amount, 2 = percentage discount, 3 = coins. */
    public static final int REWARD_FIXED_AMOUNT = 1;
    public static final int REWARD_PERCENTAGE = 2;
    /** Shopee voucher_type: 1 = shop voucher (2 = product voucher). */
    public static final int SHOP_VOUCHER = 1;
    private static final int LIST_PAGE_SIZE = 100;
    private static final int MAX_LIST_PAGES = 20;

    private final ShopeeShopApiExecutor executor;
    private final ObjectMapper mapper;

    public ShopeeVoucherClient(ShopeeShopApiExecutor executor, ObjectMapper mapper) {
        this.executor = executor;
        this.mapper = mapper;
    }

    public record ShopeeVoucher(
            long voucherId,
            String code,
            String name,
            int voucherType,
            int rewardType,
            int usageQuantity,
            int currentUsage,
            long startTime,
            long endTime,
            BigDecimal minBasketPrice,
            BigDecimal discountAmount,
            Integer percentage,
            BigDecimal maxPrice,
            List<Integer> displayChannelList
    ) {
        public ShopeeVoucher(long voucherId, String code, String name) {
            this(voucherId, code, name, SHOP_VOUCHER, REWARD_PERCENTAGE, 1, 0, 0L, 0L,
                    BigDecimal.ZERO, null, null, null, List.of());
        }
    }

    public record AddVoucherCommand(
            String voucherName,
            String voucherCode,
            int voucherType,
            int rewardType,
            int usageQuantity,
            BigDecimal minBasketPrice,
            BigDecimal discountAmount,
            Integer percentage,
            BigDecimal maxPrice,
            long startTimeSec,
            long endTimeSec,
            List<Integer> displayChannelList
    ) {
    }

    /** Creates a single-use private shop-wide percentage voucher and returns its voucher_id. */
    public long addPercentVoucher(Long connectionId, String name, String code, BigDecimal percentage,
                                  long startTimeSec, long endTimeSec) {
        return addPercentVoucher(connectionId, name, code, percentage, null, null, startTimeSec, endTimeSec);
    }

    /** Creates a single-use private shop-wide percentage voucher with optional min spend and max discount cap. */
    public long addPercentVoucher(Long connectionId, String name, String code, BigDecimal percentage,
                                  BigDecimal minBasketPrice, BigDecimal maxPrice,
                                  long startTimeSec, long endTimeSec) {
        return addVoucher(connectionId, new AddVoucherCommand(
                name,
                code,
                SHOP_VOUCHER,
                REWARD_PERCENTAGE,
                1,
                minBasketPrice != null && minBasketPrice.signum() > 0 ? minBasketPrice : BigDecimal.ZERO,
                null,
                percentage.stripTrailingZeros().intValue(),
                maxPrice != null && maxPrice.signum() > 0 ? maxPrice : null,
                startTimeSec,
                endTimeSec,
                List.of()
        ));
    }

    /** Creates a Shopee voucher via POST /api/v2/voucher/add_voucher and returns its positive voucher_id. */
    public long addVoucher(Long connectionId, AddVoucherCommand cmd) {
        ObjectNode body = mapper.createObjectNode();
        body.put("voucher_name", cmd.voucherName());
        body.put("voucher_code", cmd.voucherCode());
        body.put("start_time", cmd.startTimeSec());
        body.put("end_time", cmd.endTimeSec());
        body.put("voucher_type", cmd.voucherType() > 0 ? cmd.voucherType() : SHOP_VOUCHER);
        body.put("reward_type", cmd.rewardType());
        body.put("usage_quantity", Math.max(1, cmd.usageQuantity()));
        body.put("min_basket_price", cmd.minBasketPrice() != null && cmd.minBasketPrice().signum() > 0
                ? cmd.minBasketPrice() : BigDecimal.ZERO);
        if (cmd.rewardType() == REWARD_FIXED_AMOUNT && cmd.discountAmount() != null) {
            body.put("discount_amount", cmd.discountAmount());
        }
        if (cmd.rewardType() == REWARD_PERCENTAGE && cmd.percentage() != null) {
            body.put("percentage", cmd.percentage());
            if (cmd.maxPrice() != null && cmd.maxPrice().signum() > 0) {
                body.put("max_price", cmd.maxPrice());
            }
        }
        ArrayNode channels = body.putArray("display_channel_list");
        if (cmd.displayChannelList() != null) {
            for (Integer ch : cmd.displayChannelList()) {
                if (ch != null) {
                    channels.add(ch);
                }
            }
        }
        JsonNode data = executor.call(connectionId, "POST", "/api/v2/voucher/add_voucher", Map.of(), body.toString());
        long voucherId = data.path("voucher_id").asLong(0L);
        if (voucherId <= 0) {
            throw new ShopeeApiException("Shopee add_voucher did not return a valid voucher_id",
                    200, "error_data", null, false);
        }
        return voucherId;
    }

    /** Lists all vouchers for a connection filtered by status (all, upcoming, ongoing, expired). */
    public List<ShopeeVoucher> listVouchers(Long connectionId, String status) {
        String statusParam = (status == null || status.isBlank()) ? "all" : status.trim().toLowerCase();
        List<ShopeeVoucher> result = new ArrayList<>();
        for (int page = 1; page <= MAX_LIST_PAGES; page++) {
            Map<String, String> query = new LinkedHashMap<>();
            query.put("status", statusParam);
            query.put("page_no", String.valueOf(page));
            query.put("page_size", String.valueOf(LIST_PAGE_SIZE));
            JsonNode data = executor.call(connectionId, "GET", "/api/v2/voucher/get_voucher_list", query, null);
            JsonNode list = data.path("voucher_list");
            if (list.isArray()) {
                for (JsonNode v : list) {
                    result.add(parseVoucher(v));
                }
            }
            if (!data.path("more").asBoolean(false)) {
                break;
            }
        }
        return result;
    }

    /** Fetches detailed configuration and usage for a single voucher (GET /api/v2/voucher/get_voucher). */
    public ShopeeVoucher getVoucher(Long connectionId, long voucherId) {
        Map<String, String> query = new LinkedHashMap<>();
        query.put("voucher_id", String.valueOf(voucherId));
        JsonNode data = executor.call(connectionId, "GET", "/api/v2/voucher/get_voucher", query, null);
        return parseVoucher(data);
    }

    /** Ends an ongoing voucher immediately (POST /api/v2/voucher/end_voucher). */
    public long endVoucher(Long connectionId, long voucherId) {
        ObjectNode body = mapper.createObjectNode();
        body.put("voucher_id", voucherId);
        JsonNode data = executor.call(connectionId, "POST", "/api/v2/voucher/end_voucher", Map.of(), body.toString());
        return data.path("voucher_id").asLong(voucherId);
    }

    /** The shop's voucher with this code (any status but deleted), if any. */
    public Optional<ShopeeVoucher> findByCode(Long connectionId, String code) {
        for (ShopeeVoucher v : listVouchers(connectionId, "all")) {
            if (code.equalsIgnoreCase(v.code())) {
                return Optional.of(v);
            }
        }
        return Optional.empty();
    }

    private static ShopeeVoucher parseVoucher(JsonNode v) {
        BigDecimal minBasket = v.hasNonNull("min_basket_price")
                ? v.path("min_basket_price").decimalValue() : BigDecimal.ZERO;
        BigDecimal discountAmt = v.hasNonNull("discount_amount") && v.path("discount_amount").decimalValue().signum() > 0
                ? v.path("discount_amount").decimalValue() : null;
        Integer pct = v.hasNonNull("percentage") && v.path("percentage").asInt(0) > 0
                ? v.path("percentage").asInt() : null;
        BigDecimal maxPrice = v.hasNonNull("max_price") && v.path("max_price").decimalValue().signum() > 0
                ? v.path("max_price").decimalValue() : null;
        List<Integer> channels = null;
        if (v.has("display_channel_list") && v.path("display_channel_list").isArray()) {
            channels = new ArrayList<>();
            for (JsonNode ch : v.path("display_channel_list")) {
                channels.add(ch.asInt());
            }
        }
        return new ShopeeVoucher(
                v.path("voucher_id").asLong(),
                v.path("voucher_code").asText(""),
                v.path("voucher_name").asText(""),
                v.path("voucher_type").asInt(SHOP_VOUCHER),
                v.path("reward_type").asInt(REWARD_PERCENTAGE),
                v.path("usage_quantity").asInt(1),
                v.path("current_usage").asInt(0),
                v.path("start_time").asLong(0L),
                v.path("end_time").asLong(0L),
                minBasket,
                discountAmt,
                pct,
                maxPrice,
                channels
        );
    }
}
