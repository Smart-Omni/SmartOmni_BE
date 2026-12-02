-- Add first-class SKU cost price (COGS / Giá vốn) on product_skus so catalog,
-- pre-sale per-channel margin guardrails, What-If simulations, and AI Advisor share one source of truth.
-- SET LOCAL app.user_role = 'super_admin' is required because smartomni_migrator has NOBYPASSRLS
-- and both product_skus and ai_planning_configs enforce FORCE ROW LEVEL SECURITY.

SET LOCAL app.user_role = 'super_admin';

ALTER TABLE product_skus
    ADD COLUMN IF NOT EXISTS cost_price numeric(14,2);

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM pg_constraint
        WHERE conname = 'chk_product_skus_cost_price'
    ) THEN
        ALTER TABLE product_skus
            ADD CONSTRAINT chk_product_skus_cost_price
                CHECK (cost_price IS NULL OR cost_price >= 0);
    END IF;
END $$;

-- Backfill existing per-SKU cost_price values from ai_planning_configs (never shop-wide default rows)
UPDATE product_skus ps
SET cost_price = cfg.cost_price,
    updated_at = now()
FROM ai_planning_configs cfg
WHERE cfg.sku_id = ps.id
  AND cfg.tenant_id = ps.tenant_id
  AND cfg.cost_price IS NOT NULL
  AND ps.cost_price IS NULL;
