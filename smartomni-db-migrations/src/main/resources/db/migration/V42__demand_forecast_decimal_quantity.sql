-- V42: Store fractional daily demand predictions so slow-moving SKUs (< 0.5 units/day)
-- are not quantized to 0 units/day when aggregating over lead time.
ALTER TABLE demand_forecasts
    ALTER COLUMN predicted_quantity TYPE NUMERIC(12, 4)
    USING predicted_quantity::NUMERIC(12, 4);
