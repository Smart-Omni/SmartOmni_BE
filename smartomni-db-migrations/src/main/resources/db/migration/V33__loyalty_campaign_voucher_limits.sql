-- =========================================================
-- SMARTOMNI - V33__loyalty_campaign_voucher_limits.sql
-- Adds optional minimum order spend (min_order_amount) and
-- maximum discount cap (max_discount_amount) to loyalty
-- reward campaigns, forwarded to Shopee v2.voucher.add_voucher
-- as min_basket_price and max_price.
-- =========================================================

ALTER TABLE loyalty_reward_campaigns
    ADD COLUMN IF NOT EXISTS min_order_amount    NUMERIC(15, 2),
    ADD COLUMN IF NOT EXISTS max_discount_amount NUMERIC(15, 2);

ALTER TABLE loyalty_reward_campaigns
    ADD CONSTRAINT chk_loyalty_campaign_min_order_amount
        CHECK (min_order_amount IS NULL OR min_order_amount >= 0),
    ADD CONSTRAINT chk_loyalty_campaign_max_discount_amount
        CHECK (max_discount_amount IS NULL OR max_discount_amount > 0);

COMMENT ON COLUMN loyalty_reward_campaigns.min_order_amount IS
    'Optional minimum basket spend in VND (forwarded to Shopee min_basket_price; NULL/0 = no minimum)';
COMMENT ON COLUMN loyalty_reward_campaigns.max_discount_amount IS
    'Optional maximum discount cap in VND (forwarded to Shopee max_price; NULL = uncapped)';
