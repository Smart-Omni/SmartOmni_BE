-- V42: Extend ai_model_versions with forecasting evaluation metrics, baseline comparison,
-- feature importance, and 14-day backtest summary JSON; add composite lookup index on demand_forecasts.

ALTER TABLE ai_model_versions
    ADD COLUMN IF NOT EXISTS algorithm               varchar(64),
    ADD COLUMN IF NOT EXISTS mae                     numeric(10,4),
    ADD COLUMN IF NOT EXISTS wape                    numeric(10,4),
    ADD COLUMN IF NOT EXISTS baseline_rmse           numeric(10,4),
    ADD COLUMN IF NOT EXISTS baseline_mae            numeric(10,4),
    ADD COLUMN IF NOT EXISTS baseline_wape           numeric(10,4),
    ADD COLUMN IF NOT EXISTS training_rows           integer,
    ADD COLUMN IF NOT EXISTS sku_count               integer,
    ADD COLUMN IF NOT EXISTS history_days            integer,
    ADD COLUMN IF NOT EXISTS rollback_reason         varchar(128),
    ADD COLUMN IF NOT EXISTS feature_importance_json jsonb,
    ADD COLUMN IF NOT EXISTS backtest_summary_json   jsonb;

CREATE INDEX IF NOT EXISTS idx_demand_forecasts_tenant_version_sku_date
    ON demand_forecasts (tenant_id, model_version_id, sku_id, forecast_date);
