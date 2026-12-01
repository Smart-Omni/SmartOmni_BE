-- Shop Health & Order Outcomes support: carrier collection due timestamp, cancellation initiator/reason, and reporting indexes.

ALTER TABLE orders
    ADD COLUMN platform_collection_due_at timestamptz,
    ADD COLUMN cancel_by varchar(32),
    ADD COLUMN cancel_reason varchar(255);

CREATE INDEX idx_orders_tenant_platform_mkt_created
    ON orders (tenant_id, platform, marketplace_created_at);

CREATE INDEX idx_returns_refunds_tenant_platform_mkt_created
    ON returns_refunds (tenant_id, platform, marketplace_created_at);
