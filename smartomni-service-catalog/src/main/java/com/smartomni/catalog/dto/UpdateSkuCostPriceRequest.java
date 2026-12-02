package com.smartomni.catalog.dto;

import java.math.BigDecimal;

/**
 * Request body for updating a SKU's cost price (COGS / Giá vốn).
 * {@code costPrice} may be {@code null} to clear the configured value, or >= 0.
 */
public record UpdateSkuCostPriceRequest(BigDecimal costPrice) {
}
