-- Phase 1: Persistent Sales Calendar (extending promotion_events + platform decisions),
-- SKU/tenant AI planning configs, AI Advisor snapshots, and persistent Gemini conversations.

-- 1. Evolve promotion_events so Prophet h(t) and Sales Calendar share one canonical table
ALTER TABLE promotion_events
    ADD COLUMN event_source        varchar(32)  NOT NULL DEFAULT 'shop',
    ADD COLUMN platform            varchar(32)  NOT NULL DEFAULT 'BOTH',
    ADD COLUMN event_type          varchar(64)  NOT NULL DEFAULT 'Khuyến mãi riêng',
    ADD COLUMN expected_uplift_pct numeric(6,2),
    ADD COLUMN notes               text,
    ADD COLUMN external_ref        varchar(128),
    ADD COLUMN updated_by          bigint;

CREATE INDEX idx_promotion_events_tenant_dates
    ON promotion_events (tenant_id, start_date, end_date);

CREATE INDEX idx_promotion_items_promotion
    ON promotion_items (promotion_id, sku_id);

-- 2. Merchant JOIN/SKIP decisions on SmartOmni's canonical platform reference events
CREATE TABLE sales_calendar_decisions (
    id                  bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id           bigint       NOT NULL REFERENCES tenants(id),
    template_key        varchar(100) NOT NULL,
    event_year          integer      NOT NULL,
    event_name          varchar(200) NOT NULL,
    platform            varchar(32)  NOT NULL,
    start_date          date         NOT NULL,
    end_date            date         NOT NULL,
    decision            varchar(16)  NOT NULL,
    expected_uplift_pct numeric(6,2),
    notes               text,
    decided_by          bigint,
    created_at          timestamptz  NOT NULL DEFAULT now(),
    updated_at          timestamptz  NOT NULL DEFAULT now(),
    CONSTRAINT uq_sales_calendar_decisions UNIQUE (tenant_id, template_key),
    CONSTRAINT chk_sales_calendar_decision CHECK (decision IN ('JOIN', 'SKIP'))
);

CREATE INDEX idx_sales_calendar_decisions_tenant_dates
    ON sales_calendar_decisions (tenant_id, start_date, end_date);

-- 3. Tenant-default (sku_id IS NULL) and SKU-override planning parameters for AI Advisor
CREATE TABLE ai_planning_configs (
    id                  bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id           bigint      NOT NULL REFERENCES tenants(id),
    sku_id              bigint      REFERENCES product_skus(id) ON DELETE CASCADE,
    lead_time_days      integer     NOT NULL DEFAULT 7,
    safety_stock_days   integer     NOT NULL DEFAULT 3,
    safety_stock_units  integer,
    moq                 integer     NOT NULL DEFAULT 1,
    cost_price          numeric(14,2),
    updated_by          bigint,
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT chk_ai_planning_lead_time CHECK (lead_time_days >= 0 AND lead_time_days <= 365),
    CONSTRAINT chk_ai_planning_safety_days CHECK (safety_stock_days >= 0 AND safety_stock_days <= 365),
    CONSTRAINT chk_ai_planning_safety_units CHECK (safety_stock_units IS NULL OR safety_stock_units >= 0),
    CONSTRAINT chk_ai_planning_moq CHECK (moq >= 1 AND moq <= 100000),
    CONSTRAINT chk_ai_planning_cost CHECK (cost_price IS NULL OR cost_price >= 0)
);

CREATE UNIQUE INDEX uq_ai_planning_tenant_default
    ON ai_planning_configs (tenant_id) WHERE sku_id IS NULL;

CREATE UNIQUE INDEX uq_ai_planning_tenant_sku
    ON ai_planning_configs (tenant_id, sku_id) WHERE sku_id IS NOT NULL;

-- 4. Persisted AI Advisor analysis snapshots (replaces browser localStorage)
CREATE TABLE ai_advisor_snapshots (
    id                       bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id                bigint      NOT NULL REFERENCES tenants(id),
    period_days              integer     NOT NULL,
    generated_at             timestamptz NOT NULL DEFAULT now(),
    available_history_days   integer     NOT NULL DEFAULT 0,
    insufficient_history     boolean     NOT NULL DEFAULT false,
    include_calendar_uplift  boolean     NOT NULL DEFAULT true,
    summary_json             jsonb       NOT NULL DEFAULT '{}'::jsonb,
    sku_recommendations_json jsonb       NOT NULL DEFAULT '[]'::jsonb,
    created_by               bigint,
    created_at               timestamptz NOT NULL DEFAULT now(),
    updated_at               timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX idx_ai_advisor_snapshots_tenant_latest
    ON ai_advisor_snapshots (tenant_id, generated_at DESC);

-- 5. Persisted AI Advisor chat conversations and messages
CREATE TABLE ai_conversations (
    id                  bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id           bigint       NOT NULL REFERENCES tenants(id),
    user_id             bigint       NOT NULL,
    title               varchar(120) NOT NULL DEFAULT 'Cuộc trò chuyện mới',
    active_snapshot_id  bigint       REFERENCES ai_advisor_snapshots(id) ON DELETE SET NULL,
    created_at          timestamptz  NOT NULL DEFAULT now(),
    updated_at          timestamptz  NOT NULL DEFAULT now()
);

CREATE INDEX idx_ai_conversations_tenant_user_updated
    ON ai_conversations (tenant_id, user_id, updated_at DESC);

CREATE TABLE ai_messages (
    id                bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id         bigint      NOT NULL REFERENCES tenants(id),
    conversation_id   bigint      NOT NULL REFERENCES ai_conversations(id) ON DELETE CASCADE,
    role              varchar(16) NOT NULL,
    content           text        NOT NULL,
    context_meta_json jsonb       NOT NULL DEFAULT '{}'::jsonb,
    created_at        timestamptz NOT NULL DEFAULT now(),
    updated_at        timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT chk_ai_messages_role CHECK (role IN ('user', 'assistant'))
);

CREATE INDEX idx_ai_messages_conversation_created
    ON ai_messages (conversation_id, created_at ASC);

-- 6. Grants & PostgreSQL Row-Level Security (RLS) matching V4 / V5 / V31
GRANT SELECT, INSERT, UPDATE, DELETE ON
    sales_calendar_decisions,
    ai_planning_configs,
    ai_advisor_snapshots,
    ai_conversations,
    ai_messages
TO smartomni_app;

GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO smartomni_app;

ALTER TABLE sales_calendar_decisions ENABLE ROW LEVEL SECURITY;
ALTER TABLE sales_calendar_decisions FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON sales_calendar_decisions
    USING (tenant_id = app_current_tenant_id() OR app_is_super_admin())
    WITH CHECK (tenant_id = app_current_tenant_id() OR app_is_super_admin());

ALTER TABLE ai_planning_configs ENABLE ROW LEVEL SECURITY;
ALTER TABLE ai_planning_configs FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON ai_planning_configs
    USING (tenant_id = app_current_tenant_id() OR app_is_super_admin())
    WITH CHECK (tenant_id = app_current_tenant_id() OR app_is_super_admin());

ALTER TABLE ai_advisor_snapshots ENABLE ROW LEVEL SECURITY;
ALTER TABLE ai_advisor_snapshots FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON ai_advisor_snapshots
    USING (tenant_id = app_current_tenant_id() OR app_is_super_admin())
    WITH CHECK (tenant_id = app_current_tenant_id() OR app_is_super_admin());

ALTER TABLE ai_conversations ENABLE ROW LEVEL SECURITY;
ALTER TABLE ai_conversations FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON ai_conversations
    USING (tenant_id = app_current_tenant_id() OR app_is_super_admin())
    WITH CHECK (tenant_id = app_current_tenant_id() OR app_is_super_admin());

ALTER TABLE ai_messages ENABLE ROW LEVEL SECURITY;
ALTER TABLE ai_messages FORCE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON ai_messages
    USING (tenant_id = app_current_tenant_id() OR app_is_super_admin())
    WITH CHECK (tenant_id = app_current_tenant_id() OR app_is_super_admin());
